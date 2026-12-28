package com.exchange.ledger.domain;

import java.util.Objects;

/**
 * 분개를 유발한 원인 사건의 참조. 멱등성의 열쇠다.
 * <p>
 * 같은 {@code (type, id)} 로 두 번 기록을 시도하면 원장은 한 번만 움직인다.
 * 체결 이벤트가 at-least-once 로 재전달되는 상황을 이 한 쌍으로 방어한다.
 */
public record EntryRef(String type, String id) {

    public EntryRef {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(id, "id");
        if (type.isBlank() || id.isBlank()) {
            throw new IllegalArgumentException("ref type/id must not be blank");
        }
    }

    public static EntryRef of(String type, String id) {
        return new EntryRef(type, id);
    }

    public static EntryRef trade(String tradeId) {
        return new EntryRef("TRADE", tradeId);
    }

    public static EntryRef order(String orderId) {
        return new EntryRef("ORDER", orderId);
    }

    @Override
    public String toString() {
        return type + "/" + id;
    }
}
