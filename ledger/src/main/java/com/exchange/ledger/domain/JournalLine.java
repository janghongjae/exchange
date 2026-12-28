package com.exchange.ledger.domain;

import java.util.Objects;

/**
 * 분개선 한 줄. 금액은 항상 양수이며 증감은 {@link Direction} 이 표현한다.
 */
public record JournalLine(AccountKey account, Direction direction, Money amount) {

    public JournalLine {
        Objects.requireNonNull(account, "account");
        Objects.requireNonNull(direction, "direction");
        Objects.requireNonNull(amount, "amount");
        if (!amount.isPositive()) {
            throw new LedgerException("분개선 금액은 0보다 커야 합니다: " + amount);
        }
        if (!account.asset().equals(amount.asset())) {
            throw new LedgerException("계정 자산(%s)과 금액 자산(%s)이 다릅니다"
                    .formatted(account.asset(), amount.asset()));
        }
    }

    public static JournalLine debit(AccountKey account, Money amount) {
        return new JournalLine(account, Direction.DEBIT, amount);
    }

    public static JournalLine credit(AccountKey account, Money amount) {
        return new JournalLine(account, Direction.CREDIT, amount);
    }

    /** 잔고에 더해질 부호 있는 금액. 잔고 = SUM(signedAmount). */
    public Money signedAmount() {
        return direction == Direction.DEBIT ? amount : amount.negate();
    }

    public Asset asset() {
        return amount.asset();
    }
}
