package com.exchange.api.web;

import com.exchange.engine.OrderType;
import com.exchange.engine.Side;
import com.exchange.engine.TimeInForce;
import com.exchange.trading.application.OrderResult;
import com.exchange.trading.port.OrderRecord;

import java.math.BigDecimal;

/** 주문 API 의 요청·응답 표현. */
public final class OrderDtos {

    private OrderDtos() {
    }

    /**
     * 주문 접수 요청.
     * <p>
     * {@code price} 와 {@code quantity} 는 엔진과 같은 스케일드 정수다.
     * 사람이 읽는 소수 표기로 받는 변환 계층은 범위 밖이다.
     */
    public record PlaceOrderRequest(
            String clientOrderId,
            String symbol,
            Side side,
            OrderType type,
            TimeInForce timeInForce,
            long price,
            long quantity) {
    }

    public record OrderResponse(
            long orderId,
            String clientOrderId,
            String symbol,
            Side side,
            OrderType type,
            TimeInForce timeInForce,
            long price,
            long quantity,
            long filledQuantity,
            String status,
            String rejectReason,
            BigDecimal lockedTotal,
            BigDecimal lockedRemaining,
            boolean replay) {

        public static OrderResponse of(OrderResult result) {
            return of(result.order(), result.replay());
        }

        public static OrderResponse of(OrderRecord order, boolean replay) {
            return new OrderResponse(
                    order.id(), order.clientOrderId(), order.symbolId(),
                    order.side(), order.type(), order.timeInForce(),
                    order.price(), order.quantity(), order.filledQuantity(),
                    order.status().name(),
                    order.rejectReason() == null ? null : order.rejectReason().name(),
                    order.lockedTotal().amount(),
                    order.lockedResidual().amount(),
                    replay);
        }
    }

    public record ErrorResponse(String error, String message) {
    }
}
