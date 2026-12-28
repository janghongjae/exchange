package com.exchange.trading.domain;

/**
 * 주문 거절 사유. 엔진의 거절 사유에 더해 주문 처리 계층에서만 발생하는 사유를 포함한다.
 */
public enum OrderRejectReason {

    /** 잠글 자금이 모자라 엔진에 넣지도 못했다. */
    INSUFFICIENT_FUNDS,
    /** 주문 수량이 0 이하다. */
    INVALID_QUANTITY,
    /** 가격이 0 이하다. */
    INVALID_PRICE,
    /** W3 범위 밖인 주문 유형(시장가)이다. */
    UNSUPPORTED_ORDER_TYPE,
    /** 매칭 엔진이 거절했다. */
    ENGINE_REJECTED
}
