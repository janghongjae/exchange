package com.exchange.ledger.domain;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 하나의 사건을 표현하는 분개. 자산별로 차변 합 = 대변 합이 성립할 때만 생성된다.
 * <p>
 * 검증을 생성자에 두었기 때문에 <b>불균형 분개는 타입 수준에서 존재할 수 없다</b>.
 * 원장에 잘못된 분개가 들어갈 가능성을 DB 가 아니라 도메인에서 먼저 차단한다.
 */
public final class JournalEntry {

    private final EventType eventType;
    private final EntryRef ref;
    private final Instant occurredAt;
    private final List<JournalLine> lines;

    private JournalEntry(EventType eventType, EntryRef ref, Instant occurredAt, List<JournalLine> lines) {
        this.eventType = Objects.requireNonNull(eventType, "eventType");
        this.ref = Objects.requireNonNull(ref, "ref");
        this.occurredAt = Objects.requireNonNull(occurredAt, "occurredAt");
        Objects.requireNonNull(lines, "lines");
        if (lines.size() < 2) {
            throw new LedgerException("분개는 최소 2개의 분개선이 필요합니다: " + ref);
        }
        this.lines = List.copyOf(lines);

        Map<Asset, Money> imbalance = netByAsset();
        imbalance.values().removeIf(Money::isZero);
        if (!imbalance.isEmpty()) {
            throw new UnbalancedEntryException(ref, imbalance);
        }
    }

    public static Builder builder(EventType eventType, EntryRef ref, Instant occurredAt) {
        return new Builder(eventType, ref, occurredAt);
    }

    /** 자산별 (차변 합 - 대변 합). 유효한 분개라면 모든 값이 0 이다. */
    public Map<Asset, Money> netByAsset() {
        Map<Asset, Money> net = new LinkedHashMap<>();
        for (JournalLine line : lines) {
            net.merge(line.asset(), line.signedAmount(), Money::plus);
        }
        return net;
    }

    public EventType eventType() {
        return eventType;
    }

    public EntryRef ref() {
        return ref;
    }

    public Instant occurredAt() {
        return occurredAt;
    }

    public List<JournalLine> lines() {
        return lines;
    }

    @Override
    public String toString() {
        return "JournalEntry[%s %s lines=%d]".formatted(eventType, ref, lines.size());
    }

    public static final class Builder {

        private final EventType eventType;
        private final EntryRef ref;
        private final Instant occurredAt;
        private final List<JournalLine> lines = new ArrayList<>();

        private Builder(EventType eventType, EntryRef ref, Instant occurredAt) {
            this.eventType = eventType;
            this.ref = ref;
            this.occurredAt = occurredAt;
        }

        public Builder debit(AccountKey account, Money amount) {
            lines.add(JournalLine.debit(account, amount));
            return this;
        }

        public Builder credit(AccountKey account, Money amount) {
            lines.add(JournalLine.credit(account, amount));
            return this;
        }

        /**
         * {@code from} 에서 {@code to} 로의 자금 이동.
         * 잔고 = DEBIT - CREDIT 규약이므로 보내는 쪽이 대변, 받는 쪽이 차변이다.
         */
        public Builder transfer(AccountKey from, AccountKey to, Money amount) {
            return credit(from, amount).debit(to, amount);
        }

        public JournalEntry build() {
            return new JournalEntry(eventType, ref, occurredAt, Collections.unmodifiableList(new ArrayList<>(lines)));
        }
    }
}
