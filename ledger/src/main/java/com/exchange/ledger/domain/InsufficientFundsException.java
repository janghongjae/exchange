package com.exchange.ledger.domain;

/**
 * 사용자 계정 잔고가 음수가 되려 할 때 발생한다.
 * 애플리케이션 검사와 별개로 DB CHECK 제약({@code balances_user_non_negative_ck})이
 * 최종 방어선이며, 어댑터가 그 위반을 이 예외로 번역한다.
 */
public class InsufficientFundsException extends LedgerException {

    private final AccountKey account;

    public InsufficientFundsException(AccountKey account, Throwable cause) {
        super("잔고가 부족합니다: " + account, cause);
        this.account = account;
    }

    public InsufficientFundsException(AccountKey account, Money requested, Money available) {
        super("잔고가 부족합니다: %s (요청 %s, 보유 %s)".formatted(account, requested, available));
        this.account = account;
    }

    public AccountKey account() {
        return account;
    }
}
