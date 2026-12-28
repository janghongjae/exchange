package com.exchange.ledger.domain;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 복식부기 규칙은 DB 가 아니라 도메인에서 먼저 강제된다.
 * 불균형 분개는 생성자를 통과하지 못하므로 타입 수준에서 존재할 수 없다.
 */
class JournalEntryTest {

    private static final Instant NOW = Instant.parse("2026-01-02T03:04:05Z");

    @Test
    @DisplayName("차변 합과 대변 합이 다르면 분개가 만들어지지 않는다")
    void rejectsUnbalancedEntry() {
        assertThatThrownBy(() -> JournalEntry.builder(EventType.DEPOSIT, EntryRef.of("T", "1"), NOW)
                .debit(AccountKey.userAvailable("u1", Assets.KRW), Money.of(Assets.KRW, 1_000))
                .credit(AccountKey.gateway(Assets.KRW), Money.of(Assets.KRW, 999))
                .build())
                .isInstanceOf(UnbalancedEntryException.class)
                .hasMessageContaining("KRW");
    }

    @Test
    @DisplayName("자산별로 각각 균형이 맞아야 한다 — 전체 합이 0이어도 통과시키지 않는다")
    void requiresBalancePerAsset() {
        assertThatThrownBy(() -> JournalEntry.builder(EventType.TRADE, EntryRef.of("T", "2"), NOW)
                .debit(AccountKey.userAvailable("u1", Assets.BTC), Money.of(Assets.BTC, 1))
                .credit(AccountKey.userAvailable("u2", Assets.KRW), Money.of(Assets.KRW, 1))
                .build())
                .isInstanceOf(UnbalancedEntryException.class);
    }

    @Test
    @DisplayName("균형 잡힌 분개는 자산별 순증감이 모두 0이다")
    void balancedEntryNetsToZero() {
        JournalEntry entry = JournalEntry.builder(EventType.DEPOSIT, EntryRef.of("T", "3"), NOW)
                .transfer(AccountKey.gateway(Assets.KRW),
                        AccountKey.userAvailable("u1", Assets.KRW), Money.of(Assets.KRW, 1_000))
                .build();

        assertThat(entry.netByAsset().values()).allMatch(Money::isZero);
        assertThat(entry.lines()).hasSize(2);
    }

    @Test
    @DisplayName("분개선 금액은 0이나 음수가 될 수 없다 — 부호는 direction 이 표현한다")
    void rejectsNonPositiveAmount() {
        assertThatThrownBy(() -> JournalLine.debit(AccountKey.gateway(Assets.KRW), Money.of(Assets.KRW, 0)))
                .isInstanceOf(LedgerException.class);
        assertThatThrownBy(() -> JournalLine.debit(AccountKey.gateway(Assets.KRW), Money.of(Assets.KRW, -1)))
                .isInstanceOf(LedgerException.class);
    }

    @Test
    @DisplayName("사용자는 수수료 계정을, 시스템은 가용 계정을 가질 수 없다")
    void rejectsImpossibleAccountShapes() {
        assertThatThrownBy(() -> new AccountKey(OwnerType.USER, "u1", Assets.KRW, AccountPurpose.FEE_INCOME))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AccountKey(OwnerType.SYSTEM, "EXCHANGE", Assets.KRW, AccountPurpose.AVAILABLE))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
