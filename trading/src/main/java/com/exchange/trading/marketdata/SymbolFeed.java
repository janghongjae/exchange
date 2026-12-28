package com.exchange.trading.marketdata;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.LongConsumer;

/**
 * 심볼 하나의 시세 방송.
 *
 * <h2>왜 전용 스레드인가</h2>
 * 엔진 스레드가 직접 전송하면 느린 구독자 하나가 체결을 멈춘다.
 * 전송은 별도 스레드로 넘기고, 엔진은 큐에 넣고 바로 다음 명령으로 간다.
 *
 * <h2>구독 시점의 갭과 중복</h2>
 * 실시간 피드에서 가장 틀리기 쉬운 부분이 "스냅샷과 델타의 경계"다.
 * 스냅샷을 뜨는 사이에 발생한 갱신을 놓치면 구독자의 호가창이 영원히 어긋나고,
 * 겹쳐서 보내면 수량이 두 번 반영된다.
 * <p>
 * 여기서는 <b>구독 등록 자체를 방송 큐에 넣어</b> 해결한다.
 * 엔진 스레드가 (스냅샷, 시퀀스)를 뜬 뒤 "등록 + 스냅샷 전송" 작업을 큐에 넣으면,
 * 그 앞의 갱신은 이미 전송되었고 뒤의 갱신만 새 구독자에게 간다.
 * 경계가 큐의 순서로 정의되므로 갭도 중복도 생길 수 없다.
 * <p>
 * 덧붙여 {@link com.exchange.engine.BookChange} 는 증감이 아니라 최종 상태를 담으므로,
 * 혹시 겹쳐 받더라도 같은 값을 두 번 쓸 뿐 결과가 틀어지지 않는다.
 */
public final class SymbolFeed implements AutoCloseable {

    private final String symbolId;
    private final LongConsumer awaitDurable;
    private final ExecutorService broadcastThread;

    /** 방송 스레드에서만 접근하므로 동기화하지 않는다. */
    private final Map<String, MarketDataSubscriber> subscribers = new LinkedHashMap<>();

    public SymbolFeed(String symbolId) {
        this(symbolId, sequence -> { /* 내구성 조건 없음 */ });
    }

    /**
     * @param awaitDurable 갱신을 내보내기 전에 그 시퀀스가 디스크에 남았는지 기다리는 함수.
     *                     확정되지 않은 체결을 방송했다가 복구 후 없던 일이 되면 안 되기 때문이다.
     */
    public SymbolFeed(String symbolId, LongConsumer awaitDurable) {
        this.symbolId = symbolId;
        this.awaitDurable = awaitDurable;
        this.broadcastThread = Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "feed-" + symbolId);
            thread.setDaemon(true);
            return thread;
        });
    }

    /**
     * 구독을 등록하고 스냅샷을 보낸다.
     * <p>
     * 엔진 스레드에서 스냅샷을 뜬 직후에 호출해야 경계가 정확해진다.
     *
     * @return 등록이 끝나면 완료되는 Future. 호출자가 기다릴지는 선택이다.
     */
    public Future<?> subscribe(MarketDataSubscriber subscriber, BookSnapshot snapshot) {
        return broadcastThread.submit(() -> {
            subscribers.put(subscriber.id(), subscriber);
            deliver(subscriber, () -> subscriber.onSnapshot(snapshot));
        });
    }

    public void unsubscribe(String subscriberId) {
        broadcastThread.execute(() -> subscribers.remove(subscriberId));
    }

    /** 엔진 스레드가 호출한다. 큐에 넣고 바로 돌아온다. */
    public void publish(BookUpdate update) {
        if (update.isEmpty()) {
            return;
        }
        broadcastThread.execute(() -> {
            // 아직 디스크에 남지 않은 체결은 방송하지 않는다.
            awaitDurable.accept(update.sequence());
            for (MarketDataSubscriber subscriber : List.copyOf(subscribers.values())) {
                deliver(subscriber, () -> subscriber.onUpdate(update));
            }
        });
    }

    /** 구독자가 던진 예외는 그 구독자만 끊는다. 피드 전체를 멈추게 두지 않는다. */
    private void deliver(MarketDataSubscriber subscriber, Runnable delivery) {
        try {
            delivery.run();
        } catch (RuntimeException e) {
            subscribers.remove(subscriber.id());
            try {
                subscriber.onDisconnect("전송 실패: " + e.getMessage());
            } catch (RuntimeException ignored) {
                // 끊는 중에 또 터지면 더 할 수 있는 일이 없다.
            }
        }
    }

    /** 테스트·점검용. 방송 큐가 비워질 때까지 기다린다. */
    public void drain() {
        try {
            broadcastThread.submit(() -> null).get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("피드 대기가 중단되었습니다: " + symbolId, e);
        } catch (java.util.concurrent.ExecutionException e) {
            throw new IllegalStateException("피드 처리에 실패했습니다: " + symbolId, e);
        }
    }

    public int subscriberCount() {
        drain();
        return subscribers.size();
    }

    public String symbolId() {
        return symbolId;
    }

    @Override
    public void close() {
        List<MarketDataSubscriber> remaining = new ArrayList<>(subscribers.values());
        broadcastThread.shutdownNow();
        remaining.forEach(subscriber -> {
            try {
                subscriber.onDisconnect("피드 종료");
            } catch (RuntimeException ignored) {
                // 종료 중이다. 더 할 수 있는 일이 없다.
            }
        });
    }
}
