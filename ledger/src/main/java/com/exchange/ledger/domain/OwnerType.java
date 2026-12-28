package com.exchange.ledger.domain;

/** 계정 소유 주체. */
public enum OwnerType {
    /** 거래소 이용자. 잔고가 음수가 될 수 없다. */
    USER,
    /** 거래소 내부 계정. 반대부호 계정이므로 잔고가 음수일 수 있다. */
    SYSTEM
}
