package com.exchange.trading.application;

import com.exchange.engine.BookDepth;
import com.exchange.engine.Command;
import com.exchange.engine.EngineEvent;
import com.exchange.engine.EngineSnapshot;
import com.exchange.engine.MatchingEngine;
import com.exchange.engine.BookChange;
import com.exchange.trading.domain.TradingSymbol;
import com.exchange.trading.marketdata.BookSnapshot;
import com.exchange.trading.marketdata.BookUpdate;
import com.exchange.trading.marketdata.MarketDataSubscriber;
import com.exchange.trading.marketdata.SymbolFeed;
import com.exchange.trading.marketdata.TradeTick;
import com.exchange.wal.GroupCommitSyncer;
import com.exchange.wal.RecoveredState;
import com.exchange.wal.SymbolJournal;
import com.exchange.wal.SyncPolicy;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.LongFunction;

/**
 * 심볼 하나의 처리 파이프라인. 스레드가 둘이고, 둘 다 단일 스레드다.
 *
 * <pre>
 *   호출 스레드 ──submit──▶ [엔진 스레드] ──이벤트──▶ [투영 스레드] ──▶ 원장·주문 저장소
 *        ▲                      │                                    │
 *        │                      ▼                                    │
 *        │                    WAL(디스크)                              │
 *        └──────────────────── 투영까지 끝나면 반환 ─────────────────────┘
 * </pre>
 *
 * <h2>WAL 을 먼저 적는 이유</h2>
 * 명령은 <b>엔진에 적용하기 전에</b> 디스크에 적힌다.
 * 적고 나서 죽으면 재생이 그 명령을 다시 처리하고, 적기 전에 죽으면 없었던 일이 된다.
 * 어느 쪽이든 "응답은 줬는데 기록은 없는" 상태가 생기지 않는다.
 *
 * <h2>왜 투영을 별도 스레드로 분리했는가</h2>
 * 처음에는 호출 스레드가 직접 투영했고, 그 결과 <b>엔진 처리 순서와 원장 반영 순서가 어긋났다</b>.
 * 체결(시퀀스 10)과 취소(시퀀스 11)가 서로 다른 스레드에서 투영되면서 취소가 먼저 반영되면,
 * 아직 정산되지 않은 체결분까지 잠금 해제 대상이 되어 돈이 두 번 풀렸다.
 * 엔진 스레드가 순서대로 큐에 넣고 단일 스레드가 꺼내면, 적재 순서 = 시퀀스 순서 = 반영 순서가 된다.
 *
 * <h2>스냅샷과 WAL 비우기</h2>
 * 스냅샷을 뜬 뒤 WAL 을 비우는데, 그 전에 <b>투영이 그 시퀀스까지 따라오기를 기다린다</b>.
 * 기다리지 않고 비우면, 아직 원장에 반영되지 않은 명령이 WAL 에서 사라져 영영 복구할 수 없다.
 */
public final class SymbolEngine implements AutoCloseable {

    /** 한 트랜잭션에 묶을 명령 수의 상한. 너무 크면 잠금을 오래 쥐고, 너무 작으면 묶는 뜻이 없다. */
    private static final int MAX_PROJECTION_BATCH = 32;

    private final TradingSymbol symbol;
    private final ProjectionPipeline projection;
    private final SymbolJournal journal;
    /** 그룹 커밋을 쓸 때만 있다. 그 외에는 null 이고 내구성 대기가 필요 없다. */
    private final GroupCommitSyncer syncer;
    private final SymbolFeed feed;
    private final int snapshotEveryCommands;
    private final ExecutorService engineThread;

    /** 아래 세 필드는 엔진 스레드에서만 접근한다. */
    private MatchingEngine engine;
    private long sequence;
    private int commandsSinceSnapshot;
    /** 방송된 갱신의 개수. 구독자가 유실을 감지하는 기준이다. */
    private long publishedUpdates;

    private final RecoveredState recovered;

    public SymbolEngine(TradingSymbol symbol, EventProjection projection,
                        SymbolJournal journal, int snapshotEveryCommands) {
        this(symbol, projection, journal, snapshotEveryCommands, SyncPolicy.ALWAYS);
    }

    public SymbolEngine(TradingSymbol symbol, EventProjection projection,
                        SymbolJournal journal, int snapshotEveryCommands, SyncPolicy syncPolicy) {
        this.symbol = symbol;
        this.journal = journal;
        this.syncer = syncPolicy == SyncPolicy.GROUP
                ? new GroupCommitSyncer(journal, symbol.id())
                : null;
        this.feed = new SymbolFeed(symbol.id(), this::awaitDurable);
        this.projection = new ProjectionPipeline(symbol, projection, this::awaitDurable,
                this::durableSequence, MAX_PROJECTION_BATCH);
        this.snapshotEveryCommands = snapshotEveryCommands;
        this.engineThread = singleThread("engine-" + symbol.id());
        this.recovered = recover();
    }

    /** 기동 시 디스크에서 읽어 낸 내용. 로그·점검용이다. */
    public RecoveredState recoveredState() {
        return recovered;
    }

    /**
     * 저널에서 엔진을 되살린다.
     * <p>
     * 재생된 명령도 똑같이 투영 스레드를 거친다. 투영기가 체크포인트 이하의 명령을 건너뛰므로
     * 이미 원장에 반영된 것은 다시 반영되지 않고, 반영되지 못한 꼬리만 마저 처리된다.
     */
    private RecoveredState recover() {
        return await(engineThread.submit(() -> {
            RecoveredState state = journal.recover();

            // 저널에서 읽어 낸 명령은 정의상 이미 디스크에 있다. 동기화 스레드는 이 프로세스에서
            // 그것들이 기록되는 것을 보지 못했으므로, 알려 주지 않으면 투영이 영원히 기다린다.
            if (syncer != null) {
                syncer.markDurable(state.lastSequence());
            }

            engine = state.findSnapshot()
                    .map(snapshot -> MatchingEngine.restoredFrom(symbol.engine(), snapshot))
                    .orElseGet(() -> new MatchingEngine(symbol.engine()));

            for (Command command : state.commands()) {
                List<EngineEvent> events = engine.apply(command);
                // 재생 중에는 시세를 내보내지 않는다. 구독자가 없을뿐더러,
                // 과거의 호가 변화를 지금 일어난 일처럼 보내면 안 된다. 기록만 비운다.
                engine.drainBookChanges();
                projection.submit(command, events);
            }
            sequence = engine.lastSequence();
            projection.drain();
            return state;
        }));
    }

    /**
     * 명령을 WAL 에 적고, 엔진에 넣고, 원장까지 반영한 뒤에 돌아온다.
     *
     * @param commandFactory 엔진이 매긴 시퀀스를 받아 명령을 완성하는 함수
     */
    public List<EngineEvent> submit(LongFunction<Command> commandFactory) {
        Applied applied = await(engineThread.submit(() -> {
            Command command = commandFactory.apply(sequence + 1);

            // 먼저 적는다. 그룹 커밋에서는 파일에 쓰기만 하고 디스크로 내리는 일은 동기화 스레드가 맡는다.
            journal.append(command);
            sequence = command.sequence();
            if (syncer != null) {
                syncer.recordWritten(command.sequence());
            }

            List<EngineEvent> events = engine.apply(command);
            List<BookChange> bookChanges = engine.drainBookChanges();

            // 원장 반영은 전용 스레드가 묶어서 처리한다. 디스크 기록을 기다리는 것도 그쪽이다.
            CompletableFuture<Void> projected = projection.submit(command, events);

            // 시세는 원장 반영을 기다리지 않는다. 체결은 이미 확정되었고,
            // 시장이 그것을 아는 데 DB 왕복을 기다릴 이유가 없다.
            publish(command.sequence(), bookChanges, tradeTicks(events));

            maybeSnapshot();
            return new Applied(events, projected);
        }));

        // 원장까지 반영이 끝나야 응답을 돌려준다.
        awaitProjection(applied.projected());
        return applied.events();
    }

    private record Applied(List<EngineEvent> events, CompletableFuture<Void> projected) {
    }

    private void awaitProjection(CompletableFuture<Void> projected) {
        try {
            projected.join();
        } catch (CompletionException e) {
            if (e.getCause() instanceof RuntimeException runtime) {
                throw runtime;
            }
            if (e.getCause() instanceof Error error) {
                throw error;
            }
            throw new IllegalStateException("원장 반영에 실패했습니다: " + symbol.id(), e.getCause());
        }
    }

    /** 엔진 스레드에서만 호출된다. */
    private void maybeSnapshot() {
        if (++commandsSinceSnapshot < snapshotEveryCommands) {
            return;
        }
        commandsSinceSnapshot = 0;

        EngineSnapshot snapshot = engine.snapshot();
        // 이 시점까지의 투영 작업은 모두 큐에 들어가 있다. 큐가 비워질 때까지 기다리면
        // 그 앞의 투영이 전부 끝났다는 뜻이 된다. WAL 을 비워도 잃을 것이 없다.
        projection.drain();
        journal.snapshot(snapshot);
        markSnapshotDurable(snapshot.lastSequence());
    }

    /**
     * 스냅샷이 그 시점까지의 모든 명령을 담고 원자적으로 교체되었으므로,
     * WAL 을 비워도 그 번호까지는 디스크에 남아 있다. 기다리던 쪽을 풀어 준다.
     */
    private void markSnapshotDurable(long lastSequence) {
        if (syncer != null) {
            syncer.markDurable(lastSequence);
        }
    }

    /** 운영·테스트에서 강제로 스냅샷을 뜬다. */
    public void snapshotNow() {
        await(engineThread.submit(() -> {
            commandsSinceSnapshot = 0;
            EngineSnapshot snapshot = engine.snapshot();
            projection.drain();
            journal.snapshot(snapshot);
            markSnapshotDurable(snapshot.lastSequence());
            return null;
        }));
    }

    /** 그룹 커밋을 쓰지 않으면 즉시 통과한다. {@code append} 가 이미 디스크까지 내려 두었기 때문이다. */
    private void awaitDurable(long commandSequence) {
        if (syncer != null) {
            syncer.awaitDurable(commandSequence);
        }
    }

    /** 그룹 커밋을 쓰지 않으면 모든 명령이 이미 디스크에 있다. */
    private long durableSequence() {
        return syncer == null ? Long.MAX_VALUE : syncer.durableSequence();
    }

    /** 엔진 스레드에서만 호출된다. 갱신 번호가 방송 순서와 어긋나지 않게 하기 위해서다. */
    private void publish(long commandSequence, List<BookChange> changes, List<TradeTick> trades) {
        if (changes.isEmpty() && trades.isEmpty()) {
            // 호가도 체결도 바뀌지 않았다. 번호를 쓰지 않고 넘어간다.
            return;
        }
        feed.publish(new BookUpdate(symbol.id(), ++publishedUpdates, commandSequence, changes, trades));
    }

    private static List<TradeTick> tradeTicks(List<EngineEvent> events) {
        return events.stream()
                .filter(EngineEvent.TradeExecuted.class::isInstance)
                .map(EngineEvent.TradeExecuted.class::cast)
                .map(trade -> new TradeTick(trade.tradeId(), trade.price(), trade.quantity(),
                        trade.takerSide(), trade.timestamp()))
                .toList();
    }

    /**
     * 시세 구독을 시작한다. 스냅샷을 먼저 받고, 그 이후의 갱신을 이어서 받는다.
     * <p>
     * 스냅샷을 뜨는 것과 구독자를 등록하는 것이 <b>엔진 스레드에서 한 번에</b> 일어난다.
     * 그래서 스냅샷과 갱신 사이에 빈 틈도, 겹침도 생기지 않는다.
     * <p>
     * 이 메서드가 돌아오면 스냅샷 전송까지 끝나 있다.
     */
    public void subscribe(MarketDataSubscriber subscriber, int maxLevels) {
        Future<?> delivered = await(engineThread.submit(() -> {
            BookSnapshot snapshot = new BookSnapshot(
                    symbol.id(), publishedUpdates, sequence, engine.depth(maxLevels));
            return feed.subscribe(subscriber, snapshot);
        }));
        await(delivered);
    }

    public void unsubscribe(String subscriberId) {
        feed.unsubscribe(subscriberId);
    }

    public SymbolFeed feed() {
        return feed;
    }

    public BookDepth depth(int maxLevels) {
        return await(engineThread.submit(() -> engine.depth(maxLevels)));
    }

    public int restingOrderCount() {
        return await(engineThread.submit(() -> engine.restingOrderCount()));
    }

    public long lastSequence() {
        return await(engineThread.submit(() -> sequence));
    }

    public TradingSymbol symbol() {
        return symbol;
    }

    private ThreadPoolExecutor singleThread(String name) {
        return new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
                new LinkedBlockingQueue<>(), runnable -> {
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
        } catch (java.util.concurrent.CancellationException e) {
            throw new IllegalStateException("처리가 취소되었습니다(급사): " + symbol.id(), e);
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

    /** 정상 종료. 큐에 남은 투영 작업을 끝낸 뒤 닫는다. */
    @Override
    public void close() {
        engineThread.shutdown();
        awaitTermination(engineThread);
        if (syncer != null) {
            // 남은 기록을 모두 내려, 내구성을 기다리던 투영 작업이 멈추지 않게 한다.
            syncer.flushPending();
        }
        projection.close();
        feed.close();
        if (syncer != null) {
            syncer.close();
        }
        journal.close();
    }

    private void awaitTermination(ExecutorService executor) {
        try {
            if (!executor.awaitTermination(10, TimeUnit.SECONDS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            executor.shutdownNow();
        }
    }

    /**
     * 프로세스가 갑자기 죽은 것처럼 멈춘다. <b>큐에 남아 있던 투영 작업은 버려진다.</b>
     * <p>
     * 장애 주입 테스트를 위해 있다. 정상 종료는 {@link #close()} 다.
     * 이 경로로 멈춰도 복구가 상태를 되살릴 수 있어야 하며,
     * 그것이 WAL 과 체크포인트가 존재하는 이유다.
     */
    public void halt() {
        // 엔진 스레드는 메모리와 WAL 만 만지므로 인터럽트해도 바깥에 영향이 없다.
        engineThread.shutdownNow();

        // 내구성을 기다리던 쪽을 깨워 실패를 알린다. 실제 급사라면 응답도 가지 않는다.
        if (syncer != null) {
            syncer.abort("프로세스가 멈췄습니다 (급사 모의)");
        }

        // 투영 스레드는 다르다. DB 트랜잭션 도중에 인터럽트하면 커넥션이 잠금을 쥔 채 남아
        // 다른 스레드가 영원히 기다린다. 실제 프로세스 죽음에서는 커넥션이 끊겨 DB 가 롤백하지만,
        // 같은 JVM 안에서는 그런 일이 일어나지 않는다.
        // 그래서 큐에 남아 아직 시작하지 않은 것만 버린다.
        // 복구가 메워야 할 "반영되지 못한 꼬리"는 이것으로 충분히 만들어진다.
        projection.halt("프로세스가 멈췄습니다 (급사 모의)");
        feed.close();
        journal.close();
    }
}
