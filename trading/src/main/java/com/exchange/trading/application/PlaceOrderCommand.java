package com.exchange.trading.application;

import com.exchange.engine.OrderType;
import com.exchange.engine.Side;
import com.exchange.engine.TimeInForce;

/**
 * 주문 접수 요청.
 *
 * @param clientOrderId 호출자가 정하는 요청 식별자. 같은 값으로 다시 보내도 주문은 하나만 생긴다.
 */
public record PlaceOrderCommand(
        String clientOrderId,
        String userId,
        String symbolId,
        Side side,
        OrderType type,
        TimeInForce timeInForce,
        long price,
        long quantity) {
}
