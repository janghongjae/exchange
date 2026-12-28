package com.exchange.ledger.domain;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MoneyTest {

    @Test
    @DisplayName("자산이 허용하는 소수점 자릿수를 넘는 금액은 생성되지 않는다")
    void rejectsExcessiveScale() {
        assertThatThrownBy(() -> Money.of(Assets.KRW, "100.5"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Money.of(Assets.BTC, "0.123456789"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("의미 없는 0 패딩은 허용하고 자산 scale 로 정규화한다")
    void normalizesHarmlessTrailingZeros() {
        assertThat(Money.of(Assets.KRW, "100.00").amount()).isEqualTo(new BigDecimal("100"));
        assertThat(Money.of(Assets.BTC, "0.50000000").amount()).isEqualTo(new BigDecimal("0.50000000"));
    }

    @Test
    @DisplayName("scale 정규화 덕분에 equals 가 표기 차이에 흔들리지 않는다")
    void equalityIgnoresScaleNotation() {
        assertThat(Money.of(Assets.BTC, "0.5")).isEqualTo(Money.of(Assets.BTC, "0.50000000"));
    }

    @Test
    @DisplayName("다른 자산끼리는 연산할 수 없다")
    void rejectsCrossAssetArithmetic() {
        assertThatThrownBy(() -> Money.of(Assets.KRW, 1).plus(Money.of(Assets.BTC, 1)))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
