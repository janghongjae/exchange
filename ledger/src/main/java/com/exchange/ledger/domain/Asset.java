package com.exchange.ledger.domain;

import java.util.Objects;

/**
 * 자산 단위. {@code scale} 은 해당 자산이 허용하는 소수점 자릿수다.
 * 원화는 0, 비트코인은 8(사토시)처럼 자산마다 다르며, 이 값을 넘는 금액은 생성 시점에 거부된다.
 */
public record Asset(String code, int scale) implements Comparable<Asset> {

    public static final int MAX_SCALE = 18;

    public Asset {
        Objects.requireNonNull(code, "code");
        if (code.isBlank()) {
            throw new IllegalArgumentException("asset code must not be blank");
        }
        if (scale < 0 || scale > MAX_SCALE) {
            throw new IllegalArgumentException("scale out of range [0, %d]: %d".formatted(MAX_SCALE, scale));
        }
    }

    @Override
    public int compareTo(Asset other) {
        return code.compareTo(other.code);
    }

    @Override
    public String toString() {
        return code;
    }
}
