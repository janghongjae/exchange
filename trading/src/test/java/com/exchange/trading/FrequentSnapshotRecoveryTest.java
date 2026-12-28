package com.exchange.trading;

import com.exchange.engine.BookDepth;
import com.exchange.engine.Side;
import com.exchange.ledger.domain.AccountKey;
import com.exchange.ledger.domain.Asset;
import com.exchange.ledger.domain.Assets;
import com.exchange.trading.application.EventProjection;
import com.exchange.trading.application.OrderValidationException;
import com.exchange.trading.port.OrderRecord;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 스냅샷을 아주 자주 뜨는 상태로 동시 거래를 돌린다.
 * <p>
 * 스냅샷은 WAL 을 비운다. 비우기 전에 원장 반영이 그 시점까지 따라오지 않았다면,
 * 아직 반영되지 않은 명령이 WAL 에서 사라져 영영 복구할 수 없다.
 * 기본 주기(1,000 명령)로는 테스트에서 스냅샷이 거의 일어나지 않으므로,
 * 여기서는 3 명령마다 뜨게 해 그 경로를 집중적으로 밟는다.
 */
class FrequentSnapshotRecoveryTest extends TradingIntegrationTest {

    private static final String[] USERS = { "alice", "bob", "carol" };
    private static final long INITIAL_KRW = 1_000_000_000L;
    private static final String INITIAL_BTC = "10";
    private static final long MID_PRICE = 100_000_000L;

    @Override
    protected int snapshotEveryCommands() {
        return 3;
    }

    @Test
    @Timeout(value = 180, unit = TimeUnit.SECONDS)
    @DisplayName("스냅샷이 쏟아지는 중에 재시작해도 호가창과 돈이 모두 보존된다")
    void frequentSnapshotsSurviveRestart() throws Exception {
        for (String user : USERS) {
            deposit(user, krw(INITIAL_KRW));
            deposit(user, btc(INITIAL_BTC));
        }
        BigDecimal depositedKrw = BigDecimal.valueOf(INITIAL_KRW * USERS.length);
        BigDecimal depositedBtc = new BigDecimal(INITIAL_BTC).multiply(BigDecimal.valueOf(USERS.length));

        List<Callable<Void>> tasks = new ArrayList<>();
        for (int t = 0; t < 6; t++) {
            tasks.add(() -> {
                for (int i = 0; i < 25; i++) {
                    placeRandomOrder();
                }
                return null;
            });
        }
        try (ExecutorService pool = Executors.newFixedThreadPool(6)) {
            for (Future<Void> future : pool.invokeAll(tasks)) {
                future.get();
            }
        }

        BookDepth bookBefore = trading.depth(KRW_BTC.id(), 50);
        assertThat(bookBefore.bids().size() + bookBefore.asks().size())
                .as("호가창이 비어 있으면 복원 검증이 공허하다")
                .isPositive();

        restart();

        assertThat(trading.depth(KRW_BTC.id(), 50))
                .as("잦은 스냅샷 뒤 재시작에서 호가창이 달라졌다")
                .isEqualTo(bookBefore);

        assertThat(totalAcross(Assets.KRW))
                .as("재시작 후 KRW 총량이 변했다 — 반영되지 못한 명령이 사라졌을 수 있다")
                .isEqualByComparingTo(depositedKrw);
        assertThat(totalAcross(Assets.BTC)).isEqualByComparingTo(depositedBtc);

        assertFilledQuantitiesBalance();
        assertEngineMatchesOrderStore();
        assertLedgerIsClean();
    }

    /**
     * 스냅샷 배리어를 직접 겨냥한 테스트.
     * <p>
     * 스냅샷은 WAL 을 비운다. 그 시점에 원장 반영이 따라오지 못했다면, 아직 반영되지 않은 명령이
     * WAL 에서 사라져 영영 복구할 수 없다. 엔진은 "체결된 주문"으로, DB 는 "열린 주문"으로 알게 되고,
     * 총액은 멀쩡해 보이므로 교차 대사가 아니면 드러나지도 않는다.
     * <p>
     * 그래서 스냅샷은 <b>투영이 그 시퀀스까지 따라올 때까지 기다린다</b>.
     * 여기서는 투영을 일부러 붙잡아 두고, 스냅샷이 실제로 멈춰 서는지 확인한다.
     */
    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    @DisplayName("원장 반영이 밀려 있으면 스냅샷은 WAL 을 비우지 않고 기다린다")
    void snapshotWaitsForProjectionToCatchUp() throws Exception {
        deposit("alice", krw(1_000_000_000));

        CountDownLatch projectionStarted = new CountDownLatch(1);
        CountDownLatch releaseProjection = new CountDownLatch(1);

        engines.halt();
        startTradingStack(blockingProjection(projectionStarted, releaseProjection));

        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            // 투영이 막혀 있으므로 이 주문은 돌아오지 않는다
            Future<?> order = pool.submit(() -> buy("alice", MID_PRICE, ONE_BTC / 10));
            assertThat(projectionStarted.await(10, TimeUnit.SECONDS))
                    .as("투영이 시작되어야 상황이 성립한다").isTrue();

            Future<?> snapshot = pool.submit(() -> engines.require(KRW_BTC.id()).snapshotNow());

            assertThatThrownBy(() -> snapshot.get(2, TimeUnit.SECONDS))
                    .as("투영이 밀려 있는데 스냅샷이 WAL 을 비워 버렸다")
                    .isInstanceOf(TimeoutException.class);

            releaseProjection.countDown();
            order.get(20, TimeUnit.SECONDS);
            snapshot.get(20, TimeUnit.SECONDS);
        }

        assertEngineMatchesOrderStore();
        assertLedgerIsClean();
    }

    /** 첫 투영에서 한 번 멈춰 서는 투영기. 그 뒤로는 정상 동작한다. */
    private EventProjection blockingProjection(CountDownLatch started, CountDownLatch release) {
        EventProjection delegate = newProjector();
        AtomicBoolean blockedOnce = new AtomicBoolean();
        return (symbol, command, events) -> {
            if (blockedOnce.compareAndSet(false, true)) {
                started.countDown();
                try {
                    release.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(e);
                }
            }
            delegate.project(symbol, command, events);
        };
    }

    private void placeRandomOrder() {
        ThreadLocalRandom random = ThreadLocalRandom.current();
        String user = USERS[random.nextInt(USERS.length)];
        Side side = random.nextBoolean() ? Side.BUY : Side.SELL;
        long price = MID_PRICE + random.nextLong(-2_000_000L, 2_000_001L) / 100_000L * 100_000L;
        long quantity = random.nextLong(1, 11) * (ONE_BTC / 100);
        try {
            place(user, side, price, quantity, com.exchange.engine.TimeInForce.GTC, nextClientOrderId());
        } catch (OrderValidationException ignored) {
            // 너무 작은 주문은 거절된다. 정상 동작이다.
        }
    }

    private BigDecimal totalAcross(Asset asset) {
        BigDecimal total = ledgerRepository.balanceOf(AccountKey.feeIncome(asset)).amount();
        for (String user : USERS) {
            total = total.add(available(user, asset).amount()).add(locked(user, asset).amount());
        }
        return total;
    }

    private void assertFilledQuantitiesBalance() {
        List<OrderRecord> all = new ArrayList<>();
        for (String user : USERS) {
            all.addAll(orders.findByUser(user, 10_000));
        }
        long bought = all.stream().filter(o -> o.side() == Side.BUY)
                .mapToLong(OrderRecord::filledQuantity).sum();
        long sold = all.stream().filter(o -> o.side() == Side.SELL)
                .mapToLong(OrderRecord::filledQuantity).sum();

        assertThat(bought).as("체결된 매수 수량과 매도 수량이 다르다").isEqualTo(sold);
        assertThat(bought).as("체결이 전혀 없으면 검증이 공허하다").isPositive();
    }
}
