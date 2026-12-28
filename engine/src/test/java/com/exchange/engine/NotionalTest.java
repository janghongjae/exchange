package com.exchange.engine;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class NotionalTest {

    @Test
    @DisplayName("체결대금은 price × quantity ÷ 10^quantityScale 이다")
    void computesNotional() {
        // 1억 원/BTC 에 0.5 BTC → 5천만 원
        assertThat(Notional.notional(100_000_000L, 50_000_000L, 8)).isEqualTo(50_000_000L);
    }

    @Test
    @DisplayName("나누어떨어지지 않는 끝자리는 버린다")
    void truncatesRemainder() {
        // 3원/BTC 에 1 사토시 → 0.00000003 원 → 0원
        assertThat(Notional.notional(3L, 1L, 8)).isZero();
    }

    @Test
    @DisplayName("곱셈이 long 을 넘으면 조용히 잘리지 않고 터진다")
    void overflowFailsLoudly() {
        assertThatThrownBy(() -> Notional.notional(Long.MAX_VALUE / 2, 1_000L, 8))
                .isInstanceOf(ArithmeticException.class);
    }

    @Test
    @DisplayName("음수 입력은 거부한다")
    void rejectsNegativeInput() {
        assertThatThrownBy(() -> Notional.notional(-1L, 1L, 8))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
