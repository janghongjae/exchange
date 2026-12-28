package com.exchange.engine;

/**
 * 스케일드 정수 산술.
 * <p>
 * 돈 계산에서 {@code double} 을 쓰지 않는 것은 당연하고, {@code BigDecimal} 도 엔진 내부에서는 쓰지 않는다.
 * 객체 할당과 비교 비용이 체결 경로의 지연에 그대로 드러나기 때문이다.
 * 대신 {@code long} 스케일드 정수로 계산하고, 넘칠 수 있는 자리에서는 <b>조용히 틀리는 대신 터지게</b> 한다.
 */
public final class Notional {

    private static final long[] POW10 = new long[19];

    static {
        POW10[0] = 1L;
        for (int i = 1; i < POW10.length; i++) {
            POW10[i] = POW10[i - 1] * 10L;
        }
    }

    private Notional() {
    }

    public static long pow10(int exponent) {
        if (exponent < 0 || exponent >= POW10.length) {
            throw new IllegalArgumentException("지원 범위를 벗어난 지수입니다: " + exponent);
        }
        return POW10[exponent];
    }

    /**
     * 체결대금 = price × quantity ÷ 10^quantityScale. 결과 스케일은 {@code priceScale} 이다.
     * <p>
     * 나눗셈은 0 방향으로 버린다(truncation). 버려지는 끝자리는 항상 매수자에게 유리한 쪽이며,
     * 어떤 입력에도 같은 결과가 나오므로 재생(replay) 시 결과가 달라지지 않는다.
     * <p>
     * 곱셈이 {@code long} 을 넘으면 {@link ArithmeticException} 을 던진다.
     * 조용히 잘린 금액이 원장까지 흘러가는 것보다 즉시 멈추는 편이 낫다.
     */
    public static long notional(long price, long quantity, int quantityScale) {
        if (price < 0 || quantity < 0) {
            throw new IllegalArgumentException("가격과 수량은 음수일 수 없습니다");
        }
        long product = Math.multiplyExact(price, quantity);
        return product / pow10(quantityScale);
    }
}
