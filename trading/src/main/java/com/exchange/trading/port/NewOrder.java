package com.exchange.trading.port;

import com.exchange.engine.OrderType;
import com.exchange.engine.Side;
import com.exchange.engine.TimeInForce;
import com.exchange.ledger.domain.Money;

/** 아직 id 가 없는 주문. 저장소가 id 를 발급한다. */
public record NewOrder(
        String clientOrderId,
        String userId,
        String symbolId,
        Side side,
        OrderType type,
        TimeInForce timeInForce,
        long price,
        long quantity,
        Money lockedTotal) {
}
