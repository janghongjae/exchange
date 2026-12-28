package com.exchange.engine;

/** 주문이 거절된 이유. */
public enum RejectReason {
    INVALID_QUANTITY,
    INVALID_PRICE,
    DUPLICATE_ORDER_ID,
    /** FOK 인데 전량 체결이 불가능하다. */
    FOK_NOT_FILLABLE,
    /** 시장가인데 반대편에 유동성이 전혀 없다. */
    NO_LIQUIDITY,
    /** 취소하려는 주문이 호가창에 없다. 이미 체결되었거나 취소되었다. */
    ORDER_NOT_FOUND,
    /** 다른 사용자의 주문은 취소할 수 없다. */
    NOT_ORDER_OWNER
}
