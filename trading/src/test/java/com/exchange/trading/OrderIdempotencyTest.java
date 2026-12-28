package com.exchange.trading;

import com.exchange.engine.OrderType;
import com.exchange.engine.Side;
import com.exchange.engine.TimeInForce;
import com.exchange.ledger.domain.Assets;
import com.exchange.trading.application.OrderResult;
import com.exchange.trading.domain.OrderStatus;
import com.exchange.trading.port.NewOrder;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 주문 접수의 멱등성. 네트워크 재시도가 주문을 복제하지 못해야 한다.
 * <p>
 * 돈이 걸린 API 에서 재시도는 예외가 아니라 일상이다.
 * 클라이언트가 응답을 못 받으면 당연히 다시 보내고, 그때 주문이 두 개가 되면 사용자는 두 배로 산다.
 */
class OrderIdempotencyTest extends TradingIntegrationTest {

    private static final long PRICE = 100_000_000L;

    @Test
    @DisplayName("같은 client_order_id 로 다시 보내도 주문은 하나뿐이다")
    void duplicateRequestCreatesOneOrder() {
        deposit("alice", krw(500_000_000));
        String clientOrderId = "retry-me";

        OrderResult first = place("alice", Side.BUY, PRICE, ONE_BTC, TimeInForce.GTC, clientOrderId);
        OrderResult second = place("alice", Side.BUY, PRICE, ONE_BTC, TimeInForce.GTC, clientOrderId);

        assertThat(first.replay()).isFalse();
        assertThat(second.replay()).isTrue();
        assertThat(second.order().id()).isEqualTo(first.order().id());

        // 자금도 한 번만 잠겼다
        assertThat(locked("alice", Assets.KRW)).isEqualTo(krw(100_000_000));
        assertThat(available("alice", Assets.KRW)).isEqualTo(krw(400_000_000));
        assertThat(engines.require(KRW_BTC.id()).restingOrderCount()).isEqualTo(1);
        assertLedgerIsClean();
    }

    /**
     * 회귀 테스트. 처음 구현에서는 동시 재시도가 엔진의 DUPLICATE_ORDER_ID 거절을 받고,
     * 그것을 "주문 실패"로 해석해 <b>이미 잠긴 자금을 풀어 버렸다</b>.
     * 주문은 호가창에 살아 있는데 돈만 사라지는 상태였다.
     */
    @Test
    @DisplayName("같은 요청이 동시에 밀려들어도 주문은 하나만 생기고 자금은 잠긴 채 유지된다")
    void concurrentDuplicatesCollapseToOneOrder() throws Exception {
        deposit("alice", krw(500_000_000));
        String clientOrderId = "race";
        int attempts = 12;

        List<OrderResult> results;
        try (ExecutorService pool = Executors.newFixedThreadPool(attempts)) {
            List<Callable<OrderResult>> tasks = IntStream.range(0, attempts)
                    .<Callable<OrderResult>>mapToObj(i -> () ->
                            place("alice", Side.BUY, PRICE, ONE_BTC, TimeInForce.GTC, clientOrderId))
                    .toList();

            List<Future<OrderResult>> futures = pool.invokeAll(tasks);
            results = futures.stream().map(future -> {
                try {
                    return future.get();
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            }).toList();
        }

        assertThat(results).extracting(OrderResult::order).extracting(order -> order.id())
                .containsOnly(results.getFirst().order().id());
        assertThat(locked("alice", Assets.KRW))
                .as("동시 재시도가 잠긴 자금을 풀어 버리면 안 된다")
                .isEqualTo(krw(100_000_000));
        assertThat(available("alice", Assets.KRW)).isEqualTo(krw(400_000_000));
        assertThat(engines.require(KRW_BTC.id()).restingOrderCount()).isEqualTo(1);
        assertThat(reload(results.getFirst().order().id()).status()).isEqualTo(OrderStatus.OPEN);
        assertLedgerIsClean();
    }

    @Test
    @DisplayName("취소를 두 번 해도 두 번 풀리지 않는다")
    void duplicateCancelIsSafe() {
        deposit("alice", krw(500_000_000));
        OrderResult placed = buy("alice", PRICE, ONE_BTC);

        trading.cancel("alice", placed.order().id());
        OrderResult second = trading.cancel("alice", placed.order().id());

        assertThat(second.replay()).isTrue();
        assertThat(available("alice", Assets.KRW)).isEqualTo(krw(500_000_000));
        assertNoFundsStuckInLocked("alice");
        assertLedgerIsClean();
    }

    @Test
    @DisplayName("잠금까지만 끝나고 중단된 주문은 재시도하면 이어서 처리된다")
    void interruptedOrderResumesOnRetry() {
        deposit("alice", krw(500_000_000));
        String clientOrderId = "interrupted";

        // 자금 잠금 직전에 프로세스가 죽은 상황을 그대로 만든다:
        // 주문 레코드는 NEW 로 남아 있고 엔진에는 들어가지 않았다.
        var stranded = orders.insertIfAbsent(new NewOrder(clientOrderId, "alice", KRW_BTC.id(),
                Side.BUY, OrderType.LIMIT, TimeInForce.GTC, PRICE, ONE_BTC, krw(100_000_000)));
        assertThat(stranded.created()).isTrue();
        assertThat(stranded.order().status()).isEqualTo(OrderStatus.NEW);
        assertThat(engines.require(KRW_BTC.id()).restingOrderCount()).isZero();

        OrderResult retried = place("alice", Side.BUY, PRICE, ONE_BTC, TimeInForce.GTC, clientOrderId);

        assertThat(retried.replay()).isFalse();
        assertThat(retried.order().id()).isEqualTo(stranded.order().id());
        assertThat(retried.order().status()).isEqualTo(OrderStatus.OPEN);
        assertThat(locked("alice", Assets.KRW)).isEqualTo(krw(100_000_000));
        assertThat(engines.require(KRW_BTC.id()).restingOrderCount()).isEqualTo(1);
        assertLedgerIsClean();
    }

    @Test
    @DisplayName("사용자가 다르면 같은 client_order_id 를 써도 별개 주문이다")
    void clientOrderIdIsScopedToUser() {
        deposit("alice", krw(200_000_000));
        deposit("bob", krw(200_000_000));

        OrderResult aliceOrder = place("alice", Side.BUY, PRICE, ONE_BTC, TimeInForce.GTC, "same-id");
        OrderResult bobOrder = place("bob", Side.BUY, PRICE, ONE_BTC, TimeInForce.GTC, "same-id");

        assertThat(bobOrder.order().id()).isNotEqualTo(aliceOrder.order().id());
        assertThat(bobOrder.replay()).isFalse();
        assertThat(engines.require(KRW_BTC.id()).restingOrderCount()).isEqualTo(2);
        assertLedgerIsClean();
    }
}
