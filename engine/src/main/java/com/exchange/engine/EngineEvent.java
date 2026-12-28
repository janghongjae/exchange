package com.exchange.engine;

/**
 * 엔진 출력. 원장·시세 피드·주문 상태가 모두 이 스트림을 소비한다.
 * <p>
 * 이벤트는 엔진 상태의 변화를 남김없이 설명한다. 같은 명령 스트림에서는
 * 같은 이벤트 스트림이 나오므로, 이벤트만 다시 흘려도 하위 시스템을 복구할 수 있다.
 */
public sealed interface EngineEvent {

    long sequence();

    long timestamp();

    /** 주문이 호가창에 받아들여졌다. 체결 여부와는 무관하다. */
    record OrderAccepted(
            long sequence,
            long timestamp,
            long orderId,
            String clientOrderId,
            String userId,
            Side side,
            OrderType type,
            TimeInForce timeInForce,
            long price,
            long quantity) implements EngineEvent {
    }

    /** 주문이 거절되었다. 호가창은 전혀 바뀌지 않았다. */
    record OrderRejected(
            long sequence,
            long timestamp,
            long orderId,
            String clientOrderId,
            String userId,
            RejectReason reason) implements EngineEvent {
    }

    /**
     * 체결. 체결가는 언제나 <b>호가창에 먼저 있던 쪽(maker)</b>의 가격이다.
     * 먼저 가격을 제시해 유동성을 공급한 주문이 자기 가격을 보장받는다.
     *
     * @param notional         체결대금 (기준자산, priceScale 스케일)
     * @param makerFullyFilled 이 체결로 maker 주문이 전량 소진되어 호가창에서 빠졌는지
     */
    record TradeExecuted(
            long sequence,
            long timestamp,
            long tradeId,
            long price,
            long quantity,
            long notional,
            long takerOrderId,
            String takerUserId,
            Side takerSide,
            long makerOrderId,
            String makerUserId,
            boolean makerFullyFilled) implements EngineEvent {
    }

    /**
     * 주문 잔량이 호가창에서 빠졌다.
     * <p>
     * 원장은 이 이벤트를 받아 잠긴 자금을 푼다. 전량 체결된 주문은 풀 잔량이 없으므로
     * 이 이벤트가 발생하지 않는다.
     */
    record OrderCanceled(
            long sequence,
            long timestamp,
            long orderId,
            String userId,
            long remainingQuantity,
            CancelCause cause) implements EngineEvent {
    }

    /** 잔량이 호가창에서 빠진 이유. */
    enum CancelCause {
        /** 사용자가 취소를 요청했다. */
        USER_REQUESTED,
        /** IOC 주문의 즉시 체결되지 않은 잔량. */
        IOC_REMAINDER,
        /** 시장가 주문이 유동성을 소진하고 남은 잔량. */
        MARKET_REMAINDER
    }
}
