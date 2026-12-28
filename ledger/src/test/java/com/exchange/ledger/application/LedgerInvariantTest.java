package com.exchange.ledger.application;

import com.exchange.ledger.adapter.PostgresLedgerTest;
import com.exchange.ledger.domain.AccountKey;
import com.exchange.ledger.domain.Assets;
import com.exchange.ledger.domain.EntryRef;
import com.exchange.ledger.domain.InsufficientFundsException;
import com.exchange.ledger.domain.Money;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 원장이 보장한다고 선언한 불변식들을 실제로 지키는지 확인한다. */
class LedgerInvariantTest extends PostgresLedgerTest {

    private static final Instant NOW = Instant.parse("2026-01-02T03:04:05Z");

    @Test
    @DisplayName("입금·잠금·체결·수수료를 모두 거쳐도 자산별 전 계정 합계는 0이다")
    void assetTotalsAlwaysNetToZero() {
        ledger.deposit("buyer", Money.of(Assets.KRW, 50_000_000), EntryRef.of("DEPOSIT", "d1"), NOW);
        ledger.deposit("seller", Money.of(Assets.BTC, "1.5"), EntryRef.of("DEPOSIT", "d2"), NOW);
        ledger.lockForOrder("buyer", Money.of(Assets.KRW, 50_000_000), "o1", NOW);
        ledger.lockForOrder("seller", Money.of(Assets.BTC, "0.5"), "o2", NOW);

        ledger.settleTrade(new TradeSettlement("t1", "buyer", "seller",
                Money.of(Assets.BTC, "0.5"), Money.of(Assets.KRW, 50_000_000),
                Money.of(Assets.BTC, "0.00025"), Money.of(Assets.KRW, 25_000), NOW));

        assertThat(repository.derivedAssetTotals().values()).allMatch(Money::isZero);

        var report = reconciliation.verify();
        assertThat(report.isClean()).as(report.describe()).isTrue();
    }

    @Test
    @DisplayName("체결 후 수수료만큼 거래소 수수료 계정이 늘어난다")
    void feesAccrueToExchangeAccount() {
        ledger.deposit("buyer", Money.of(Assets.KRW, 10_000_000), EntryRef.of("DEPOSIT", "d1"), NOW);
        ledger.deposit("seller", Money.of(Assets.BTC, "1"), EntryRef.of("DEPOSIT", "d2"), NOW);
        ledger.lockForOrder("buyer", Money.of(Assets.KRW, 10_000_000), "o1", NOW);
        ledger.lockForOrder("seller", Money.of(Assets.BTC, "0.1"), "o2", NOW);

        ledger.settleTrade(new TradeSettlement("t1", "buyer", "seller",
                Money.of(Assets.BTC, "0.1"), Money.of(Assets.KRW, 10_000_000),
                Money.of(Assets.BTC, "0.00005"), Money.of(Assets.KRW, 5_000), NOW));

        assertThat(repository.balanceOf(AccountKey.feeIncome(Assets.BTC)))
                .isEqualTo(Money.of(Assets.BTC, "0.00005"));
        assertThat(repository.balanceOf(AccountKey.feeIncome(Assets.KRW)))
                .isEqualTo(Money.of(Assets.KRW, 5_000));
    }

    @Test
    @DisplayName("잔고보다 많이 출금하면 거부되고 원장은 전혀 움직이지 않는다")
    void overdraftIsRejectedAndLeavesNoTrace() {
        ledger.deposit("u1", Money.of(Assets.KRW, 1_000), EntryRef.of("DEPOSIT", "d1"), NOW);

        assertThatThrownBy(() -> ledger.withdraw("u1", Money.of(Assets.KRW, 1_001),
                EntryRef.of("WITHDRAWAL", "w1"), NOW))
                .isInstanceOf(InsufficientFundsException.class);

        assertThat(ledger.availableBalance("u1", Assets.KRW)).isEqualTo(Money.of(Assets.KRW, 1_000));
        // 롤백되었으므로 실패한 분개의 ref 는 남아 있지 않다 — 재시도가 막히면 안 된다
        assertThat(repository.findByRef(EntryRef.of("WITHDRAWAL", "w1"))).isEmpty();
        assertThat(reconciliation.verify().isClean()).isTrue();
    }

    @Test
    @DisplayName("보유량을 넘겨 잠글 수 없다")
    void cannotLockMoreThanAvailable() {
        ledger.deposit("u1", Money.of(Assets.BTC, "0.5"), EntryRef.of("DEPOSIT", "d1"), NOW);

        assertThatThrownBy(() -> ledger.lockForOrder("u1", Money.of(Assets.BTC, "0.6"), "o1", NOW))
                .isInstanceOf(InsufficientFundsException.class);

        assertThat(ledger.lockedBalance("u1", Assets.BTC)).isEqualTo(Money.zero(Assets.BTC));
    }

    @Test
    @DisplayName("잔고 캐시는 언제나 원장에서 다시 계산한 값과 일치한다")
    void cachedBalancesMatchDerivedBalances() {
        ledger.deposit("u1", Money.of(Assets.KRW, 7_777), EntryRef.of("DEPOSIT", "d1"), NOW);
        ledger.lockForOrder("u1", Money.of(Assets.KRW, 3_000), "o1", NOW);
        ledger.unlock("u1", Money.of(Assets.KRW, 1_000), "o1", NOW);

        var derived = repository.derivedBalances();
        for (var snapshot : repository.balances()) {
            assertThat(snapshot.balance()).isEqualTo(derived.get(snapshot.account()));
        }
        assertThat(ledger.availableBalance("u1", Assets.KRW)).isEqualTo(Money.of(Assets.KRW, 5_777));
        assertThat(ledger.lockedBalance("u1", Assets.KRW)).isEqualTo(Money.of(Assets.KRW, 2_000));
    }

    @Test
    @DisplayName("기록된 분개는 수정도 삭제도 할 수 없다 — DB 트리거가 막는다")
    void ledgerIsAppendOnly() throws SQLException {
        ledger.deposit("u1", Money.of(Assets.KRW, 1_000), EntryRef.of("DEPOSIT", "d1"), NOW);

        try (Connection connection = dataSource.getConnection();
             Statement statement = connection.createStatement()) {

            assertThatThrownBy(() -> statement.execute("UPDATE journal_lines SET amount = 999999"))
                    .isInstanceOf(SQLException.class)
                    .hasMessageContaining("append-only");

            assertThatThrownBy(() -> statement.execute("DELETE FROM journal_entries"))
                    .isInstanceOf(SQLException.class)
                    .hasMessageContaining("append-only");
        }

        assertThat(ledger.availableBalance("u1", Assets.KRW)).isEqualTo(Money.of(Assets.KRW, 1_000));
    }
}
