package com.exchange.trading;

import com.exchange.engine.BookDepth;
import com.exchange.engine.Command;
import com.exchange.engine.EngineEvent;
import com.exchange.engine.TimeInForce;
import com.exchange.ledger.domain.Assets;
import com.exchange.trading.application.EventProjection;
import com.exchange.trading.application.OrderResult;
import com.exchange.trading.application.ProjectedCommand;
import com.exchange.trading.domain.OrderStatus;
import com.exchange.trading.domain.TradingSymbol;
import com.exchange.trading.port.OrderRecord;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * W4 의 핵심. <b>프로세스가 죽었다 깨어나도 아무 일 없던 것처럼 이어지는가.</b>
 * <p>
 * 재시작은 메모리에 있던 엔진을 통째로 버리고 저널(WAL + 스냅샷)만으로 다시 세우는 것이다.
 * 엔진이 결정론적이기 때문에 같은 명령을 같은 순서로 다시 흘리면 같은 상태가 나온다 —
 * W2 에서 테스트로 못 박아 둔 그 성질을 여기서 실제로 쓴다.
 */
class CrashRecoveryTest extends TradingIntegrationTest {

    private static final long PRICE = 100_000_000L;

    @Test
    @DisplayName("재시작하면 호가창이 그대로 되살아난다")
    void bookSurvivesRestart() {
        deposit("alice", krw(1_000_000_000));
        deposit("bob", btc("5"));

        buy("alice", 99_000_000L, ONE_BTC);
        buy("alice", 98_000_000L, ONE_BTC * 2);
        sell("bob", 101_000_000L, ONE_BTC);
        sell("bob", 102_000_000L, ONE_BTC / 2);

        BookDepth before = trading.depth(KRW_BTC.id(), 10);
        assertThat(engines.require(KRW_BTC.id()).restingOrderCount()).isEqualTo(4);

        restart();

        assertThat(trading.depth(KRW_BTC.id(), 10))
                .as("재시작 후 호가창이 달라졌다")
                .isEqualTo(before);
        assertThat(engines.require(KRW_BTC.id()).restingOrderCount()).isEqualTo(4);
        assertLedgerIsClean();
    }

    @Test
    @DisplayName("재시작한 뒤에도 그 호가에 정상적으로 체결된다")
    void tradingContinuesAfterRestart() {
        deposit("maker", btc("1"));
        deposit("taker", krw(200_000_000));

        sell("maker", PRICE, ONE_BTC);
        restart();

        OrderResult bought = buy("taker", PRICE, ONE_BTC);

        assertThat(bought.order().status()).isEqualTo(OrderStatus.FILLED);
        assertThat(available("taker", Assets.BTC)).isEqualTo(btc("0.999"));
        assertThat(available("maker", Assets.KRW)).isEqualTo(krw(99_950_000));
        assertNoFundsStuckInLocked("maker", "taker");
        assertLedgerIsClean();
    }

    @Test
    @DisplayName("재시작을 반복해도 결과가 달라지지 않는다")
    void repeatedRestartsAreIdempotent() {
        deposit("alice", krw(500_000_000));
        deposit("bob", btc("2"));

        sell("bob", PRICE, ONE_BTC);
        buy("alice", PRICE, ONE_BTC / 2);
        buy("alice", 95_000_000L, ONE_BTC);

        var balancesBefore = snapshotBalances();
        BookDepth bookBefore = trading.depth(KRW_BTC.id(), 10);

        for (int i = 0; i < 3; i++) {
            restart();
            assertThat(snapshotBalances())
                    .as("%d번째 재시작에서 잔고가 변했다", i + 1)
                    .isEqualTo(balancesBefore);
            assertThat(trading.depth(KRW_BTC.id(), 10)).isEqualTo(bookBefore);
        }
        assertLedgerIsClean();
    }

    @Test
    @DisplayName("스냅샷을 뜬 뒤 재시작해도 상태가 같다")
    void snapshotThenRestartPreservesState() {
        deposit("alice", krw(1_000_000_000));
        deposit("bob", btc("3"));

        sell("bob", PRICE, ONE_BTC);
        buy("alice", 99_000_000L, ONE_BTC);
        engines.require(KRW_BTC.id()).snapshotNow();
        // 스냅샷 이후에도 명령이 더 들어온다. 복구는 스냅샷 + 그 뒤 WAL 을 합쳐야 한다.
        sell("bob", 101_000_000L, ONE_BTC);
        OrderResult filled = buy("alice", PRICE, ONE_BTC);

        var balancesBefore = snapshotBalances();
        BookDepth bookBefore = trading.depth(KRW_BTC.id(), 10);

        restart();

        assertThat(trading.depth(KRW_BTC.id(), 10)).isEqualTo(bookBefore);
        assertThat(snapshotBalances()).isEqualTo(balancesBefore);
        assertThat(reload(filled.order().id()).status()).isEqualTo(OrderStatus.FILLED);
        assertLedgerIsClean();
    }

    /**
     * 가장 중요한 시나리오.
     * <p>
     * 엔진은 명령을 처리했고 WAL 에도 적혔는데, 원장에 반영하는 도중 프로세스가 죽었다.
     * 재시작하면 WAL 재생이 그 명령을 다시 처리하고 투영도 다시 시도한다.
     * 이때 <b>이미 반영된 부분이 두 번 반영되면 안 된다</b>.
     */
    @Test
    @DisplayName("원장 반영 도중 죽어도, 재시작 후 정확히 한 번만 반영된다")
    void interruptedProjectionIsAppliedExactlyOnceAfterRestart() {
        deposit("maker", btc("1"));
        deposit("taker", krw(200_000_000));

        sell("maker", PRICE, ONE_BTC);

        // 지금까지의 명령은 정상 처리된 상태다. 그 이후 들어올 명령의 투영만 터지게 만든다.
        long sequenceSoFar = engines.require(KRW_BTC.id()).lastSequence();
        engines.halt();
        startTradingStack(failProjectionAfterSequence(sequenceSoFar));

        assertThatThrownBy(() -> buy("taker", PRICE, ONE_BTC))
                .hasMessageContaining("투영 중단");

        // 체결은 엔진에서 일어났지만 원장에는 아직 반영되지 않았다
        assertThat(available("taker", Assets.BTC))
                .as("투영이 끊겼으므로 아직 자산이 넘어오지 않았어야 한다")
                .isEqualTo(btc("0"));

        // 프로세스가 죽었다 다시 뜬다
        crashAndRestart(newProjector());

        // 재생이 끊겼던 투영을 마저 처리한다
        assertThat(available("taker", Assets.BTC)).isEqualTo(btc("0.999"));
        assertThat(available("maker", Assets.KRW)).isEqualTo(krw(99_950_000));
        assertNoFundsStuckInLocked("maker", "taker");
        assertLedgerIsClean();

        // 다시 재시작해도 더 늘어나지 않는다
        var balances = snapshotBalances();
        restart();
        assertThat(snapshotBalances())
                .as("재생이 반복되면서 체결이 두 번 반영되었다")
                .isEqualTo(balances);

        List<OrderRecord> allOrders = orders.findByUser("taker", 100);
        assertThat(allOrders).singleElement().satisfies(order -> {
            assertThat(order.filledQuantity())
                    .as("체결 수량이 두 번 더해졌다")
                    .isEqualTo(ONE_BTC);
            assertThat(order.status()).isEqualTo(OrderStatus.FILLED);
        });
    }

    @Test
    @DisplayName("WAL 에 적히기 전에 죽은 명령은 없었던 일이 된다")
    void commandsNotYetWrittenSimplyNeverHappened() {
        deposit("alice", krw(500_000_000));
        buy("alice", PRICE, ONE_BTC);

        long sequenceBefore = engines.require(KRW_BTC.id()).lastSequence();
        restart();

        assertThat(engines.require(KRW_BTC.id()).lastSequence())
                .as("재시작 후 시퀀스가 이어지지 않으면 재생이 어긋난다")
                .isEqualTo(sequenceBefore);
        assertThat(engines.require(KRW_BTC.id()).restingOrderCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("IOC·취소까지 섞인 긴 흐름도 재시작 후 그대로다")
    void longMixedFlowSurvivesRestart() {
        deposit("alice", krw(2_000_000_000));
        deposit("bob", btc("10"));

        for (int i = 0; i < 20; i++) {
            long price = PRICE + (i % 5) * 1_000_000L;
            if (i % 3 == 0) {
                sell("bob", price, ONE_BTC / 10);
            } else if (i % 3 == 1) {
                buy("alice", price, ONE_BTC / 10, TimeInForce.IOC);
            } else {
                OrderResult resting = buy("alice", price - 10_000_000L, ONE_BTC / 10);
                if (i % 6 == 2) {
                    trading.cancel("alice", resting.order().id());
                }
            }
        }

        var balancesBefore = snapshotBalances();
        BookDepth bookBefore = trading.depth(KRW_BTC.id(), 20);

        restart();

        assertThat(trading.depth(KRW_BTC.id(), 20)).isEqualTo(bookBefore);
        assertThat(snapshotBalances()).isEqualTo(balancesBefore);
        assertLedgerIsClean();
    }

    // --- 도구 ---

    private List<String> snapshotBalances() {
        return List.of("alice", "bob", "maker", "taker").stream()
                .map(user -> "%s KRW=%s/%s BTC=%s/%s".formatted(user,
                        available(user, Assets.KRW), locked(user, Assets.KRW),
                        available(user, Assets.BTC), locked(user, Assets.BTC)))
                .toList();
    }

    /**
     * 주어진 시퀀스보다 뒤의 명령을 투영할 때 터지는 투영기.
     * <p>
     * 기동 시 재생되는 명령(시퀀스가 그 이하)은 정상 처리한다.
     * 그래야 "정상 운영 중에 투영만 끊긴" 상황을 정확히 재현할 수 있다.
     */
    private EventProjection failProjectionAfterSequence(long lastGoodSequence) {
        EventProjection delegate = newProjector();
        return (TradingSymbol symbol, List<ProjectedCommand> batch) -> {
            if (batch.stream().anyMatch(unit -> unit.sequence() > lastGoodSequence)) {
                throw new IllegalStateException("투영 중단 (장애 주입)");
            }
            delegate.project(symbol, batch);
        };
    }
}
