package com.exchange.trading.domain;

/**
 * 수수료율. 베이시스 포인트(1bp = 0.01%) 단위다.
 * <p>
 * 유동성을 공급한 쪽(maker)에 낮은 요율을 매기는 것이 일반적이다.
 *
 * @param makerBps 호가창에 먼저 있던 주문에 적용
 * @param takerBps 그 호가를 가져간 주문에 적용
 */
public record FeePolicy(int makerBps, int takerBps) {

    private static final int BPS_DENOMINATOR = 10_000;

    public static final FeePolicy DEFAULT = new FeePolicy(5, 10);

    public FeePolicy {
        if (makerBps < 0 || takerBps < 0) {
            throw new IllegalArgumentException("수수료율은 음수일 수 없습니다");
        }
        if (makerBps > BPS_DENOMINATOR || takerBps > BPS_DENOMINATOR) {
            throw new IllegalArgumentException("수수료율이 100% 를 넘을 수 없습니다");
        }
    }

    /**
     * 받는 금액에서 떼는 수수료. 내림(truncation)하므로 수수료는 절대 과다 청구되지 않는다.
     * 1원 미만의 수수료는 0이 된다.
     */
    public long feeOn(long amount, boolean taker) {
        if (amount < 0) {
            throw new IllegalArgumentException("수수료 대상 금액은 음수일 수 없습니다");
        }
        int bps = taker ? takerBps : makerBps;
        return Math.multiplyExact(amount, (long) bps) / BPS_DENOMINATOR;
    }
}
