package com.exchange.engine;

/** 주문 유형. */
public enum OrderType {
    /** 지정가. 명시한 가격보다 불리하게 체결되지 않는다. */
    LIMIT,
    /** 시장가. 가격 제한 없이 반대편 호가를 쓸어 담는다. */
    MARKET
}
