package com.exchange.ledger.domain;

/**
 * 분개 방향.
 * <p>
 * 이 원장의 부호 규약: <b>잔고 = SUM(DEBIT) - SUM(CREDIT)</b>.
 * 사용자 자산 계정은 차변(DEBIT)으로 늘어나고, 게이트웨이·수수료 계정은 대변(CREDIT)으로 늘어난다.
 */
public enum Direction {

    DEBIT(1),
    CREDIT(-1);

    private final int signum;

    Direction(int signum) {
        this.signum = signum;
    }

    public int signum() {
        return signum;
    }

    public Direction opposite() {
        return this == DEBIT ? CREDIT : DEBIT;
    }
}
