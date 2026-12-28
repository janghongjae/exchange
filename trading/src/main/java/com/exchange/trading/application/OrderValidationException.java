package com.exchange.trading.application;

import com.exchange.trading.domain.OrderRejectReason;

/**
 * 주문이 되기 전에 걸러진 요청. 주문 레코드를 만들지 않으므로 재시도해도 상태가 남지 않는다.
 */
public class OrderValidationException extends RuntimeException {

    private final OrderRejectReason reason;

    public OrderValidationException(OrderRejectReason reason, String message) {
        super(message);
        this.reason = reason;
    }

    public OrderRejectReason reason() {
        return reason;
    }
}
