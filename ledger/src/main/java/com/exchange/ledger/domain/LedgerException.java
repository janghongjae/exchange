package com.exchange.ledger.domain;

/** 원장 규칙 위반의 최상위 타입. */
public class LedgerException extends RuntimeException {

    public LedgerException(String message) {
        super(message);
    }

    public LedgerException(String message, Throwable cause) {
        super(message, cause);
    }
}
