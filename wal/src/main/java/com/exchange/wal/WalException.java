package com.exchange.wal;

/** WAL 입출력·형식 오류. */
public class WalException extends RuntimeException {

    public WalException(String message) {
        super(message);
    }

    public WalException(String message, Throwable cause) {
        super(message, cause);
    }
}
