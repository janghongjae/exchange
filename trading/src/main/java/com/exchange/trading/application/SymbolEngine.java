package com.exchange.trading.application;

import com.exchange.engine.BookDepth;
import com.exchange.engine.Command;
import com.exchange.engine.EngineEvent;
import com.exchange.engine.MatchingEngine;
import com.exchange.trading.domain.TradingSymbol;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.LongFunction;

/**
 * 심볼 하나의 처리 파이프라인. 스레드가 둘이고, 둘 다 단일 스레드다.
 *
 * <pre>
 *   호출 스레드 ──submit──▶ [엔진 스레드] ──이벤트──▶ [투영 스레드] ──▶ 원장·주문 저장소
 *        ▲                                                      │
 *        └──────────────────── 투영까지 끝나면 반환 ─────────────────┘
 * </pre>
 *
 * <h2>왜 투영을 별도 스레드로 분리했는가</h2>
 * 처음에는 호출 스레드가 직접 투영했다. 그러자 <b>엔진 처리 순서와 원장 반영 순서가 어긋났다</b>.
 * 체결(시퀀스 10)과 취소(시퀀스 11)가 서로 다른 스레드에서 투영되면서 취소가 먼저 반영되면,
 * 아직 정산되지 않은 체결분까지 잠금 해제 대상이 되어 돈이 두 번 풀렸다.
 * <p>
 * 투영 작업을 <b>엔진 스레드가 순서대로 큐에 넣고</b> 단일 스레드가 꺼내 처리하면,
 * 큐 적재 순서 = 시퀀스 순서 = 원장 반영 순서가 정의상 보장된다.
 * <p>
 * 엔진 스레드는 여전히 DB 를 건드리지 않는다. 메모리만 만진다는 엔진의 전제(ADR-0001)가 유지된다.
 *
 * <h2>시퀀스를 엔진 스레드에서 매기는 이유</h2>
 * 호출 스레드가 미리 번호를 받아 가면 발급 순서와 도착 순서가 달라질 수 있다.
 * 번호 발급을 엔진 스레드 안에 두면 발급 순서와 처리 순서가 정의상 같아진다.
 */
public final class SymbolEngine implements AutoCloseable {

    private final TradingSymbol symbol;
    private final MatchingEngine engine;
    private final EventProjection projection;
    private final ExecutorService engineThread;
    private final ExecutorService projectionThread;

    /** 엔진 스레드에서만 접근하므로 동기화하지 않는다. */
    private long sequence;

    public SymbolEngine(TradingSymbol symbol, EventProjection projection) {
        this.symbol = symbol;
        this.engine = new MatchingEngine(symbol.engine());
        this.projection = projection;
        this.engineThread = singleThread("engine-" + symbol.id());
        this.projectionThread = singleThread("projector-" + symbol.id());
    }

    /**
     * 명령을 엔진에 넣고, 그 결과가 원장까지 반영된 뒤에 돌아온다.
     *
     * @param at             이 명령의 처리 시각. 원장 분개에 그대로 쓰인다.
     * @param commandFactory 엔진이 매긴 시퀀스를 받아 명령을 완성하는 함수
     */
    public List<EngineEvent> submit(Instant at, LongFunction<Command> commandFactory) {
        Future<Future<List<EngineEvent>>> pipeline = engineThread.submit(() -> {
            List<EngineEvent> events = engine.apply(commandFactory.apply(++sequence));
            // 엔진 스레드가 순서대로 제출하므로 투영 순서도 시퀀스 순서가 된다.
            return projectionThread.submit(() -> {
                projection.project(symbol, events, at);
                return events;
            });
        });
        return await(await(pipeline));
    }

    public BookDepth depth(int maxLevels) {
        return await(engineThread.submit(() -> engine.depth(maxLevels)));
    }

    public int restingOrderCount() {
        return await(engineThread.submit(engine::restingOrderCount));
    }

    public TradingSymbol symbol() {
        return symbol;
    }

    private ExecutorService singleThread(String name) {
        return Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, name);
            thread.setDaemon(true);
            return thread;
        });
    }

    private <T> T await(Future<T> future) {
        try {
            return future.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("처리가 중단되었습니다: " + symbol.id(), e);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException runtime) {
                throw runtime;
            }
            if (cause instanceof Error error) {
                throw error;
            }
            throw new IllegalStateException("처리에 실패했습니다: " + symbol.id(), cause);
        }
    }

    @Override
    public void close() {
        engineThread.shutdownNow();
        projectionThread.shutdownNow();
    }
}
