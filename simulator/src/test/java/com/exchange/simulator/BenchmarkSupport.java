package com.exchange.simulator;

import com.exchange.engine.Symbol;
import com.exchange.ledger.domain.Assets;
import com.exchange.trading.domain.FeePolicy;
import com.exchange.trading.domain.TradingSymbol;

/** 벤치마크들이 공유하는 설정과 도구. */
final class BenchmarkSupport {

    static final TradingSymbol KRW_BTC = new TradingSymbol(
            Symbol.of("KRW-BTC", "BTC", "KRW", 0, 8),
            Assets.BTC, Assets.KRW, FeePolicy.DEFAULT);

    private BenchmarkSupport() {
    }

    /**
     * {@code System.nanoTime()} 두 번 호출의 비용을 잰다.
     * <p>
     * 매칭 한 번이 1µs 아래인데 측정 자체가 50ns 를 먹으면, 그 50ns 는 측정값에 그대로 섞인다.
     * 숫자를 내놓을 때 이 값을 함께 적어야 읽는 사람이 판단할 수 있다.
     */
    static long measureClockOverheadNanos(int samples) {
        // JIT 가 자리 잡도록 먼저 돌린다
        for (int i = 0; i < samples; i++) {
            long ignored = System.nanoTime() - System.nanoTime();
            if (ignored == Long.MIN_VALUE) {
                throw new IllegalStateException("도달할 수 없는 분기");
            }
        }
        long total = 0;
        for (int i = 0; i < samples; i++) {
            long start = System.nanoTime();
            long end = System.nanoTime();
            total += end - start;
        }
        return total / samples;
    }
}
