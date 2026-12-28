package com.exchange.ledger.application;

import com.exchange.ledger.adapter.PostgresLedgerTest;
import com.exchange.ledger.domain.Assets;
import com.exchange.ledger.domain.EntryRef;
import com.exchange.ledger.domain.Money;
import com.exchange.ledger.port.PostedEntry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 멱등성: 같은 사건이 몇 번 전달되어도 원장은 한 번만 움직인다.
 * 체결 이벤트가 at-least-once 로 재전달되는 상황을 이 테스트가 대변한다.
 */
class LedgerIdempotencyTest extends PostgresLedgerTest {

    private static final Instant NOW = Instant.parse("2026-01-02T03:04:05Z");

    @Test
    @DisplayName("같은 ref 로 두 번 입금해도 잔고는 한 번만 늘어난다")
    void duplicateDepositAppliesOnce() {
        EntryRef ref = EntryRef.of("DEPOSIT", "dep-1");

        PostedEntry first = ledger.deposit("u1", Money.of(Assets.KRW, 1_000_000), ref, NOW);
        PostedEntry second = ledger.deposit("u1", Money.of(Assets.KRW, 1_000_000), ref, NOW);

        assertThat(first.alreadyExisted()).isFalse();
        assertThat(second.alreadyExisted()).isTrue();
        assertThat(second.id()).isEqualTo(first.id());
        assertThat(ledger.availableBalance("u1", Assets.KRW))
                .isEqualTo(Money.of(Assets.KRW, 1_000_000));
        assertThat(reconciliation.verify().isClean()).isTrue();
    }

    @Test
    @DisplayName("같은 ref 가 동시에 밀려들어도 분개는 정확히 하나만 기록된다")
    void concurrentDuplicatesCollapseToOneEntry() throws Exception {
        EntryRef ref = EntryRef.of("DEPOSIT", "dep-race");
        int attempts = 16;

        try (ExecutorService pool = Executors.newFixedThreadPool(attempts)) {
            List<Callable<PostedEntry>> tasks = IntStream.range(0, attempts)
                    .<Callable<PostedEntry>>mapToObj(i ->
                            () -> ledger.deposit("u1", Money.of(Assets.KRW, 500_000), ref, NOW))
                    .toList();

            List<Future<PostedEntry>> results = pool.invokeAll(tasks);

            long applied = 0;
            for (Future<PostedEntry> future : results) {
                if (!future.get().alreadyExisted()) {
                    applied++;
                }
            }
            assertThat(applied).isEqualTo(1);
        }

        assertThat(ledger.availableBalance("u1", Assets.KRW))
                .isEqualTo(Money.of(Assets.KRW, 500_000));
        assertThat(reconciliation.verify().isClean()).isTrue();
    }

    @Test
    @DisplayName("체결 정산도 재전달에 안전하다")
    void duplicateTradeSettlementAppliesOnce() {
        ledger.deposit("buyer", Money.of(Assets.KRW, 100_000_000), EntryRef.of("DEPOSIT", "b1"), NOW);
        ledger.deposit("seller", Money.of(Assets.BTC, "2"), EntryRef.of("DEPOSIT", "s1"), NOW);
        ledger.lockForOrder("buyer", Money.of(Assets.KRW, 100_000_000), "order-b", NOW);
        ledger.lockForOrder("seller", Money.of(Assets.BTC, "1"), "order-s", NOW);

        TradeSettlement settlement = new TradeSettlement(
                "trade-1", "buyer", "seller",
                Money.of(Assets.BTC, "1"), Money.of(Assets.KRW, 100_000_000),
                Money.of(Assets.BTC, "0.0005"), Money.of(Assets.KRW, 50_000), NOW);

        ledger.settleTrade(settlement);
        PostedEntry replay = ledger.settleTrade(settlement);

        assertThat(replay.alreadyExisted()).isTrue();
        assertThat(ledger.availableBalance("buyer", Assets.BTC)).isEqualTo(Money.of(Assets.BTC, "0.9995"));
        assertThat(ledger.availableBalance("seller", Assets.KRW)).isEqualTo(Money.of(Assets.KRW, 99_950_000));
        assertThat(reconciliation.verify().isClean()).isTrue();
    }
}
