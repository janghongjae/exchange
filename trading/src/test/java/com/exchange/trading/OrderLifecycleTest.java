package com.exchange.trading;

import com.exchange.engine.TimeInForce;
import com.exchange.ledger.domain.AccountKey;
import com.exchange.ledger.domain.Assets;
import com.exchange.trading.application.OrderResult;
import com.exchange.trading.application.TradingService;
import com.exchange.trading.domain.OrderStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 주문 접수부터 체결·정산까지 돈이 맞게 흐르는지 확인한다. */
class OrderLifecycleTest extends TradingIntegrationTest {

    private static final long PRICE = 100_000_000L;

    @Test
    @DisplayName("주문을 넣으면 자금이 잠기고, 취소하면 그대로 돌아온다")
    void placingLocksFundsAndCancelingReturnsThem() {
        deposit("alice", krw(500_000_000));

        OrderResult placed = buy("alice", PRICE, ONE_BTC);

        assertThat(placed.order().status()).isEqualTo(OrderStatus.OPEN);
        assertThat(available("alice", Assets.KRW)).isEqualTo(krw(400_000_000));
        assertThat(locked("alice", Assets.KRW)).isEqualTo(krw(100_000_000));

        trading.cancel("alice", placed.order().id());

        assertThat(reload(placed.order().id()).status()).isEqualTo(OrderStatus.CANCELED);
        assertThat(available("alice", Assets.KRW)).isEqualTo(krw(500_000_000));
        assertNoFundsStuckInLocked("alice");
        assertLedgerIsClean();
    }

    @Test
    @DisplayName("체결되면 자산과 대금이 오가고 수수료가 거래소로 간다")
    void tradeMovesAssetsAndFees() {
        deposit("buyer", krw(200_000_000));
        deposit("seller", btc("2"));

        sell("seller", PRICE, ONE_BTC);
        buy("buyer", PRICE, ONE_BTC);

        // 매수자가 taker(10bp) → 받은 1 BTC 에서 0.001 BTC
        assertThat(available("buyer", Assets.BTC)).isEqualTo(btc("0.999"));
        assertThat(available("buyer", Assets.KRW)).isEqualTo(krw(100_000_000));
        // 매도자가 maker(5bp) → 받은 1억 원에서 5만 원
        assertThat(available("seller", Assets.KRW)).isEqualTo(krw(99_950_000));
        assertThat(available("seller", Assets.BTC)).isEqualTo(btc("1"));

        assertThat(ledgerRepository.balanceOf(AccountKey.feeIncome(Assets.BTC)))
                .isEqualTo(btc("0.001"));
        assertThat(ledgerRepository.balanceOf(AccountKey.feeIncome(Assets.KRW)))
                .isEqualTo(krw(50_000));

        assertNoFundsStuckInLocked("buyer", "seller");
        assertLedgerIsClean();
    }

    @Test
    @DisplayName("지정가보다 싸게 체결되면 차액이 사용자에게 돌아온다")
    void priceImprovementIsRefunded() {
        deposit("buyer", krw(200_000_000));
        deposit("seller", btc("1"));

        // 매도 호가는 1억. 매수자는 1억 5천만까지 낼 의향으로 주문한다.
        sell("seller", PRICE, ONE_BTC);
        OrderResult bought = buy("buyer", 150_000_000L, ONE_BTC);

        assertThat(bought.order().status()).isEqualTo(OrderStatus.FILLED);
        // 1억 5천만을 잠갔지만 1억에 체결되었으므로 5천만이 돌아와야 한다
        assertThat(reload(bought.order().id()).lockedTotal()).isEqualTo(krw(150_000_000));
        assertThat(reload(bought.order().id()).lockedUsed()).isEqualTo(krw(100_000_000));
        assertThat(available("buyer", Assets.KRW)).isEqualTo(krw(100_000_000));
        assertNoFundsStuckInLocked("buyer", "seller");
        assertLedgerIsClean();
    }

    @Test
    @DisplayName("부분 체결 후 취소하면 남은 잠금만 풀린다")
    void partialFillThenCancelReleasesOnlyRemainder() {
        deposit("buyer", krw(300_000_000));
        deposit("seller", btc("1"));

        OrderResult bought = buy("buyer", PRICE, ONE_BTC * 2);
        assertThat(locked("buyer", Assets.KRW)).isEqualTo(krw(200_000_000));

        sell("seller", PRICE, ONE_BTC);

        assertThat(reload(bought.order().id()).status()).isEqualTo(OrderStatus.PARTIALLY_FILLED);
        assertThat(reload(bought.order().id()).filledQuantity()).isEqualTo(ONE_BTC);
        assertThat(locked("buyer", Assets.KRW)).isEqualTo(krw(100_000_000));

        trading.cancel("buyer", bought.order().id());

        assertThat(reload(bought.order().id()).status()).isEqualTo(OrderStatus.CANCELED);
        assertThat(available("buyer", Assets.KRW)).isEqualTo(krw(200_000_000));
        assertNoFundsStuckInLocked("buyer", "seller");
        assertLedgerIsClean();
    }

    @Test
    @DisplayName("IOC 주문의 미체결 잔량은 즉시 잠금이 풀린다")
    void iocRemainderIsUnlockedImmediately() {
        deposit("buyer", krw(300_000_000));
        deposit("seller", btc("1"));

        sell("seller", PRICE, ONE_BTC / 2);
        OrderResult bought = buy("buyer", PRICE, ONE_BTC, TimeInForce.IOC);

        assertThat(reload(bought.order().id()).status()).isEqualTo(OrderStatus.CANCELED);
        assertThat(reload(bought.order().id()).filledQuantity()).isEqualTo(ONE_BTC / 2);
        // 1억을 잠갔고 5천만만 썼으므로 5천만이 즉시 돌아온다
        assertThat(available("buyer", Assets.KRW)).isEqualTo(krw(250_000_000));
        assertNoFundsStuckInLocked("buyer", "seller");
        assertLedgerIsClean();
    }

    @Test
    @DisplayName("FOK 가 거절되면 잠갔던 자금이 전액 돌아온다")
    void rejectedFokReleasesFullLock() {
        deposit("buyer", krw(300_000_000));
        deposit("seller", btc("1"));

        sell("seller", PRICE, ONE_BTC / 2);
        OrderResult bought = buy("buyer", PRICE, ONE_BTC, TimeInForce.FOK);

        assertThat(reload(bought.order().id()).status()).isEqualTo(OrderStatus.REJECTED);
        assertThat(available("buyer", Assets.KRW)).isEqualTo(krw(300_000_000));
        assertNoFundsStuckInLocked("buyer");
        assertLedgerIsClean();
    }

    @Test
    @DisplayName("잔고가 모자라면 엔진에 들어가지도 않는다")
    void insufficientFundsNeverReachesTheEngine() {
        deposit("alice", krw(50_000_000));

        OrderResult result = buy("alice", PRICE, ONE_BTC);

        assertThat(result.order().status()).isEqualTo(OrderStatus.REJECTED);
        assertThat(result.events()).isEmpty();
        assertThat(engines.require(KRW_BTC.id()).restingOrderCount())
                .as("거절된 주문이 호가창에 들어가면 안 된다")
                .isZero();
        assertThat(available("alice", Assets.KRW)).isEqualTo(krw(50_000_000));
        assertLedgerIsClean();
    }

    @Test
    @DisplayName("남의 주문은 조회도 취소도 할 수 없다")
    void cannotTouchAnotherUsersOrder() {
        deposit("alice", krw(200_000_000));
        OrderResult placed = buy("alice", PRICE, ONE_BTC);

        assertThatThrownBy(() -> trading.cancel("mallory", placed.order().id()))
                .isInstanceOf(TradingService.OrderNotFoundException.class);
        assertThatThrownBy(() -> trading.order("mallory", placed.order().id()))
                .isInstanceOf(TradingService.OrderNotFoundException.class);

        assertThat(reload(placed.order().id()).status()).isEqualTo(OrderStatus.OPEN);
    }

    @Test
    @DisplayName("여러 호가를 한 번에 쓸어 담아도 잔고가 정확하다")
    void sweepingMultipleLevelsSettlesCorrectly() {
        deposit("buyer", krw(500_000_000));
        deposit("s1", btc("1"));
        deposit("s2", btc("1"));

        sell("s1", 100_000_000L, ONE_BTC);
        sell("s2", 110_000_000L, ONE_BTC);

        OrderResult bought = buy("buyer", 110_000_000L, ONE_BTC * 2);

        assertThat(reload(bought.order().id()).status()).isEqualTo(OrderStatus.FILLED);
        // 1억 + 1억 1천만 = 2억 1천만 지출, 2억 2천만 잠갔으므로 1천만 환불
        assertThat(available("buyer", Assets.KRW)).isEqualTo(krw(290_000_000));
        assertThat(available("buyer", Assets.BTC)).isEqualTo(btc("1.998"));
        assertNoFundsStuckInLocked("buyer", "s1", "s2");
        assertLedgerIsClean();
    }

    @Test
    @DisplayName("주문 금액이 최소 단위보다 작으면 거절한다")
    void rejectsDustOrders() {
        deposit("alice", krw(1_000_000));

        assertThatThrownBy(() -> buy("alice", 1L, 1L))
                .hasMessageContaining("너무 작습니다");
    }
}
