package com.exchange.ledger.domain;

/** 원장을 움직인 사건의 종류. DB CHECK 제약과 값이 일치해야 한다. */
public enum EventType {
    DEPOSIT,
    WITHDRAWAL,
    ORDER_LOCK,
    ORDER_UNLOCK,
    TRADE,
    FEE,
    /** 정정 분개(역분개). 기존 분개를 수정하는 대신 반대 분개를 추가한다. */
    ADJUSTMENT
}
