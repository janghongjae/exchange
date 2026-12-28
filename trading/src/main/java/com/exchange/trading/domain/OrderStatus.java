package com.exchange.trading.domain;

/**
 * 주문의 생애.
 * <pre>
 *   NEW ──┬─→ REJECTED                     (자금 부족, 엔진 거절)
 *         └─→ OPEN ──┬─→ PARTIALLY_FILLED ──┬─→ FILLED
 *                    │                      └─→ CANCELED
 *                    └─→ FILLED / CANCELED
 * </pre>
 * NEW 는 "주문 레코드는 만들었지만 아직 엔진에 들어가지 않은" 중간 상태다.
 * 이 상태로 남은 주문은 처리 도중 중단된 것이므로, 같은 client_order_id 로 재시도하면 이어서 처리된다.
 */
public enum OrderStatus {

    NEW,
    OPEN,
    PARTIALLY_FILLED,
    FILLED,
    CANCELED,
    REJECTED;

    public boolean isTerminal() {
        return this == FILLED || this == CANCELED || this == REJECTED;
    }

    public boolean isResting() {
        return this == OPEN || this == PARTIALLY_FILLED;
    }
}
