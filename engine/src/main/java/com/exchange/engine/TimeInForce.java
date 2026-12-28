package com.exchange.engine;

/** 주문의 유효 조건. */
public enum TimeInForce {
    /** Good Till Cancel — 체결되지 않은 잔량은 호가창에 남는다. */
    GTC,
    /** Immediate Or Cancel — 즉시 체결 가능한 만큼만 체결하고 잔량은 취소한다. */
    IOC,
    /** Fill Or Kill — 전량 즉시 체결이 불가능하면 한 건도 체결하지 않고 거절한다. */
    FOK
}
