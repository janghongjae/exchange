package com.exchange.trading;

import com.exchange.engine.Side;
import com.exchange.engine.TimeInForce;
import com.exchange.ledger.domain.AccountKey;
import com.exchange.ledger.domain.Asset;
import com.exchange.ledger.domain.Assets;
import com.exchange.trading.application.OrderResult;
import com.exchange.trading.application.OrderValidationException;
import com.exchange.trading.port.OrderRecord;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * W3 에서 가장 중요한 테스트.
 * <p>
 * 여러 사용자가 동시에 주문을 쏟아붓고 취소하고 체결시킨 뒤,
 * <b>시스템 전체의 돈이 처음과 똑같은지</b> 확인한다.
 * 어느 경로 하나라도 잠금 해제를 빠뜨리거나 정산을 두 번 하면 여기서 드러난다.
 * <p>
 * 개별 주문의 성패는 보지 않는다. 자금 부족으로 거절되는 것도 정상 동작이다.
 */
class NoFundsLeakTest extends TradingIntegrationTest {

    private static final String[] USERS = { "alice", "bob", "carol", "dave" };
    private static final long INITIAL_KRW = 1_000_000_000L;
    private static final String INITIAL_BTC = "10";
    private static final long MID_PRICE = 100_000_000L;

    private static final int THREADS = 8;
    private static final int ORDERS_PER_THREAD = 40;

    @Test
    @Timeout(value = 180, unit = TimeUnit.SECONDS)
    @DisplayName("동시 주문·체결·취소가 뒤섞여도 시스템 전체의 돈은 변하지 않는다")
    void totalFundsAreConservedUnderConcurrentTrading() throws Exception {
        for (String user : USERS) {
            deposit(user, krw(INITIAL_KRW));
            deposit(user, btc(INITIAL_BTC));
        }
        BigDecimal depositedKrw = BigDecimal.valueOf(INITIAL_KRW * USERS.length);
        BigDecimal depositedBtc = new BigDecimal(INITIAL_BTC).multiply(BigDecimal.valueOf(USERS.length));

        Queue<Long> placedOrderIds = new ConcurrentLinkedQueue<>();

        List<Callable<Void>> tasks = new ArrayList<>();
        for (int t = 0; t < THREADS; t++) {
            tasks.add(() -> {
                for (int i = 0; i < ORDERS_PER_THREAD; i++) {
                    tradeOnce(placedOrderIds);
                }
                return null;
            });
        }

        try (ExecutorService pool = Executors.newFixedThreadPool(THREADS)) {
            for (Future<Void> future : pool.invokeAll(tasks)) {
                future.get();
            }
        }

        cancelEverythingStillOpen();

        // --- 검증 ---

        assertThat(placedOrderIds).as("주문이 실제로 들어가야 테스트가 의미를 가진다").isNotEmpty();

        List<OrderRecord> allOrders = allOrders();
        assertThat(allOrders)
                .as("모든 주문이 종료 상태여야 한다")
                .allSatisfy(order -> assertThat(order.status().isTerminal()).isTrue());

        assertNoFundsStuckInLocked(USERS);

        assertThat(totalAcross(Assets.KRW))
                .as("KRW 총량이 변했다 — 어딘가에서 돈이 생기거나 사라졌다")
                .isEqualByComparingTo(depositedKrw);
        assertThat(totalAcross(Assets.BTC))
                .as("BTC 총량이 변했다")
                .isEqualByComparingTo(depositedBtc);

        assertFilledQuantitiesBalance(allOrders);
        assertLedgerIsClean();
    }

    private void tradeOnce(Queue<Long> placedOrderIds) {
        ThreadLocalRandom random = ThreadLocalRandom.current();
        String user = USERS[random.nextInt(USERS.length)];

        // 10% 는 기존 주문 취소
        if (random.nextInt(10) == 0) {
            Long target = placedOrderIds.poll();
            if (target != null) {
                OrderRecord order = reload(target);
                if (!order.status().isTerminal()) {
                    trading.cancel(order.userId(), target);
                }
                return;
            }
        }

        Side side = random.nextBoolean() ? Side.BUY : Side.SELL;
        // 중간가 ±2% 범위. 교차하는 주문과 쌓이는 주문이 섞이도록.
        long price = MID_PRICE + random.nextLong(-2_000_000L, 2_000_001L) / 100_000L * 100_000L;
        long quantity = random.nextLong(1, 21) * (ONE_BTC / 100);
        TimeInForce tif = switch (random.nextInt(10)) {
            case 0 -> TimeInForce.IOC;
            case 1 -> TimeInForce.FOK;
            default -> TimeInForce.GTC;
        };

        try {
            OrderResult result = place(user, side, price, quantity, tif, nextClientOrderId());
            if (!result.order().status().isTerminal()) {
                placedOrderIds.add(result.order().id());
            }
        } catch (OrderValidationException ignored) {
            // 너무 작은 주문은 거절된다. 정상 동작이다.
        }
    }

    private void cancelEverythingStillOpen() {
        for (OrderRecord order : allOrders()) {
            if (order.status().isResting()) {
                trading.cancel(order.userId(), order.id());
            }
        }
    }

    /** 저장소에서 직접 읽는다. TradingService.orders() 는 조회 한도가 있어 전수 검증에 쓸 수 없다. */
    private List<OrderRecord> allOrders() {
        List<OrderRecord> all = new ArrayList<>();
        for (String user : USERS) {
            all.addAll(orders.findByUser(user, 10_000));
        }
        return all;
    }

    /** 사용자 가용 잔고 + 거래소 수수료 수익. 시스템 안에 남아 있어야 할 전부다. */
    private BigDecimal totalAcross(Asset asset) {
        BigDecimal total = ledgerRepository.balanceOf(AccountKey.feeIncome(asset)).amount();
        for (String user : USERS) {
            total = total.add(available(user, asset).amount())
                    .add(locked(user, asset).amount());
        }
        return total;
    }

    /** 사고판 수량은 정확히 같아야 한다. 한쪽만 늘어나면 자산이 복제된 것이다. */
    private void assertFilledQuantitiesBalance(List<OrderRecord> orders) {
        long bought = orders.stream().filter(o -> o.side() == Side.BUY)
                .mapToLong(OrderRecord::filledQuantity).sum();
        long sold = orders.stream().filter(o -> o.side() == Side.SELL)
                .mapToLong(OrderRecord::filledQuantity).sum();

        assertThat(bought).as("체결된 매수 수량과 매도 수량이 다르다").isEqualTo(sold);
        assertThat(bought).as("체결이 전혀 없으면 테스트가 의미를 가지지 않는다").isPositive();
    }
}
