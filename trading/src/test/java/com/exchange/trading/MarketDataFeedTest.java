package com.exchange.trading;

import com.exchange.engine.BookDepth;
import com.exchange.engine.Side;
import com.exchange.engine.TimeInForce;
import com.exchange.trading.application.OrderResult;
import com.exchange.trading.application.OrderValidationException;
import com.exchange.trading.domain.OrderStatus;
import com.exchange.trading.marketdata.BookSnapshot;
import com.exchange.trading.marketdata.BookUpdate;
import com.exchange.trading.marketdata.MarketDataSubscriber;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 실시간 시세 피드. 검증하는 것은 하나다 —
 * <b>스냅샷 + 갱신만 받아서 거래소와 똑같은 호가창을 그릴 수 있는가.</b>
 */
class MarketDataFeedTest extends TradingIntegrationTest {

    private static final long PRICE = 100_000_000L;
    private static final int DEPTH_LEVELS = 50;

    @Test
    @DisplayName("구독하면 현재 호가창을 스냅샷으로 먼저 받는다")
    void subscriptionStartsWithSnapshot() {
        deposit("alice", krw(500_000_000));
        buy("alice", 99_000_000L, ONE_BTC);
        buy("alice", 98_000_000L, ONE_BTC);

        MirrorSubscriber mirror = subscribe("s1");

        assertThat(mirror.hasSnapshot()).isTrue();
        assertThat(mirror.bidLines()).containsExactly(
                "99000000:" + ONE_BTC, "98000000:" + ONE_BTC);
        assertThat(mirror.askLines()).isEmpty();
    }

    @Test
    @DisplayName("구독 이후의 호가 변화가 갱신으로 이어진다")
    void updatesFollowTheSnapshot() {
        deposit("alice", krw(500_000_000));
        deposit("bob", btc("2"));

        MirrorSubscriber mirror = subscribe("s1");

        buy("alice", 99_000_000L, ONE_BTC);
        sell("bob", 101_000_000L, ONE_BTC);
        drainFeed();

        assertThat(mirror.gapReason()).isNull();
        assertThat(mirror.bidLines()).containsExactly("99000000:" + ONE_BTC);
        assertThat(mirror.askLines()).containsExactly("101000000:" + ONE_BTC);
        assertMirrorMatchesEngine(mirror);
    }

    @Test
    @DisplayName("체결은 호가 변화와 함께 체결 정보로도 나간다")
    void tradesAreBroadcast() {
        deposit("maker", btc("1"));
        deposit("taker", krw(200_000_000));

        sell("maker", PRICE, ONE_BTC);
        MirrorSubscriber mirror = subscribe("s1");
        buy("taker", PRICE, ONE_BTC);
        drainFeed();

        assertThat(mirror.trades()).singleElement().satisfies(trade -> {
            assertThat(trade.price()).isEqualTo(PRICE);
            assertThat(trade.quantity()).isEqualTo(ONE_BTC);
            assertThat(trade.takerSide()).isEqualTo(Side.BUY);
        });
        // 매도 호가가 사라졌다
        assertThat(mirror.askLines()).isEmpty();
        assertMirrorMatchesEngine(mirror);
    }

    /**
     * 엔진 시퀀스를 갱신 번호로 쓸 수 없는 이유를 그대로 검증한다.
     * <p>
     * 호가창을 바꾸지 않은 명령은 방송되지 않는다. 그런 명령도 엔진 시퀀스는 소비하므로,
     * 시퀀스를 그대로 내보내면 구독자 쪽에서 번호에 구멍이 보인다.
     * 그 구멍을 "유실"과 구별할 방법이 없다.
     */
    @Test
    @DisplayName("호가를 바꾸지 않은 명령은 갱신 번호를 소비하지 않는다")
    void noiseDoesNotConsumeUpdateIds() {
        deposit("alice", krw(500_000_000));
        MirrorSubscriber mirror = subscribe("s1");

        buy("alice", 99_000_000L, ONE_BTC);

        // 엔진까지 들어가지만 호가창은 건드리지 않는 명령.
        // 반대편에 유동성이 없는 FOK 는 엔진이 거절하고 호가창을 그대로 둔다.
        OrderResult killed = buy("alice", 99_000_000L, ONE_BTC, TimeInForce.FOK);
        assertThat(killed.order().status())
                .as("이 명령은 엔진까지 가서 거절되어야 의미가 있다")
                .isEqualTo(OrderStatus.REJECTED);

        buy("alice", 98_000_000L, ONE_BTC);
        drainFeed();

        assertThat(mirror.gapReason())
                .as("빈 갱신을 보내지 않으면서도 번호는 연속이어야 한다")
                .isNull();
        assertThat(mirror.updatesApplied()).isEqualTo(2);
    }

    @Test
    @DisplayName("구독자 하나가 터져도 끊기는 것은 그 구독자뿐이다")
    void brokenSubscriberIsEvictedAlone() {
        deposit("alice", krw(500_000_000));

        MirrorSubscriber healthy = subscribe("healthy");
        ExplodingSubscriber broken = new ExplodingSubscriber("broken");
        engines.require(KRW_BTC.id()).subscribe(broken, DEPTH_LEVELS);

        buy("alice", 99_000_000L, ONE_BTC);
        buy("alice", 98_000_000L, ONE_BTC);
        drainFeed();

        assertThat(broken.disconnectReason()).isNotNull();
        assertThat(healthy.disconnectReason()).isNull();
        assertThat(healthy.updatesApplied()).isEqualTo(2);
        assertThat(engines.require(KRW_BTC.id()).feed().subscriberCount()).isEqualTo(1);
    }

    /**
     * 이 테스트가 피드의 존재 이유다.
     * <p>
     * 주문이 쏟아지는 <b>도중에</b> 구독을 시작한다. 스냅샷을 뜨는 사이에 발생한 갱신을
     * 놓치면 구독자의 호가창이 영원히 어긋나고, 겹쳐 받으면 수량이 두 번 반영된다.
     * 끝나고 나서 구독자의 호가창과 거래소의 호가창이 한 호가도 다르지 않아야 한다.
     */
    @Test
    @Timeout(value = 120, unit = TimeUnit.SECONDS)
    @DisplayName("주문이 쏟아지는 도중에 구독해도 호가창이 정확히 재현된다")
    void subscribingMidFlightStillReconstructsTheBook() throws Exception {
        for (String user : List.of("alice", "bob", "carol")) {
            deposit(user, krw(1_000_000_000));
            deposit(user, btc("10"));
        }

        AtomicBoolean stop = new AtomicBoolean();
        AtomicInteger placed = new AtomicInteger();

        List<Callable<Void>> traffic = new ArrayList<>();
        for (int t = 0; t < 4; t++) {
            traffic.add(() -> {
                while (!stop.get()) {
                    placeRandomOrder();
                    placed.incrementAndGet();
                }
                return null;
            });
        }

        try (ExecutorService pool = Executors.newFixedThreadPool(4)) {
            List<Future<Void>> running = new ArrayList<>();
            traffic.forEach(task -> running.add(pool.submit(task)));

            // 주문이 흐르는 한가운데서 구독을 시작한다
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
            while (placed.get() < 40 && System.nanoTime() < deadline) {
                TimeUnit.MILLISECONDS.sleep(2);
            }
            MirrorSubscriber mirror = subscribe("mid-flight");

            while (placed.get() < 160 && System.nanoTime() < deadline) {
                TimeUnit.MILLISECONDS.sleep(2);
            }
            stop.set(true);
            for (Future<Void> future : running) {
                future.get(30, TimeUnit.SECONDS);
            }
            drainFeed();

            assertThat(mirror.gapReason()).as("갱신 번호에 구멍이 생겼다").isNull();
            assertThat(mirror.updatesApplied()).as("갱신이 없으면 검증이 공허하다").isGreaterThan(20);
            assertMirrorMatchesEngine(mirror);
        }
    }

    // --- 도구 ---

    private MirrorSubscriber subscribe(String id) {
        MirrorSubscriber mirror = new MirrorSubscriber(id);
        engines.require(KRW_BTC.id()).subscribe(mirror, DEPTH_LEVELS);
        return mirror;
    }

    private void drainFeed() {
        engines.require(KRW_BTC.id()).feed().drain();
    }

    private void assertMirrorMatchesEngine(MirrorSubscriber mirror) {
        BookDepth actual = trading.depth(KRW_BTC.id(), DEPTH_LEVELS);
        assertThat(mirror.bidLines())
                .as("구독자의 매수 호가가 거래소와 다르다")
                .isEqualTo(MirrorSubscriber.linesOf(actual.bids()));
        assertThat(mirror.askLines())
                .as("구독자의 매도 호가가 거래소와 다르다")
                .isEqualTo(MirrorSubscriber.linesOf(actual.asks()));
    }

    private void placeRandomOrder() {
        ThreadLocalRandom random = ThreadLocalRandom.current();
        String user = List.of("alice", "bob", "carol").get(random.nextInt(3));
        Side side = random.nextBoolean() ? Side.BUY : Side.SELL;
        long price = PRICE + random.nextLong(-2_000_000L, 2_000_001L) / 100_000L * 100_000L;
        long quantity = random.nextLong(1, 11) * (ONE_BTC / 100);
        try {
            place(user, side, price, quantity, TimeInForce.GTC, nextClientOrderId());
        } catch (OrderValidationException ignored) {
            // 너무 작은 주문은 거절된다. 정상 동작이다.
        }
    }

    /** 전송할 때마다 터지는 구독자. */
    private static final class ExplodingSubscriber implements MarketDataSubscriber {
        private final String id;
        private String disconnectReason;

        ExplodingSubscriber(String id) {
            this.id = id;
        }

        @Override
        public String id() {
            return id;
        }

        @Override
        public void onSnapshot(BookSnapshot snapshot) {
            // 스냅샷은 받는다. 문제는 그다음부터다.
        }

        @Override
        public void onUpdate(BookUpdate update) {
            throw new IllegalStateException("전송 소켓이 닫혔다");
        }

        @Override
        public void onDisconnect(String reason) {
            disconnectReason = reason;
        }

        String disconnectReason() {
            return disconnectReason;
        }
    }
}
