package com.exchange.trading.application;

import com.exchange.engine.EngineEvent;
import com.exchange.trading.port.OrderRecord;

import java.util.List;

/**
 * 주문 처리 결과.
 *
 * @param replay 같은 요청이 이미 처리되어 있어 이번 호출이 아무것도 바꾸지 않았으면 true
 */
public record OrderResult(OrderRecord order, List<EngineEvent> events, boolean replay) {

    public OrderResult {
        events = List.copyOf(events);
    }

    static OrderResult processed(OrderRecord order, List<EngineEvent> events) {
        return new OrderResult(order, events, false);
    }

    static OrderResult replayed(OrderRecord order) {
        return new OrderResult(order, List.of(), true);
    }
}
