package com.exchange.simulator;

import org.HdrHistogram.Histogram;

import java.util.concurrent.TimeUnit;

/**
 * 지연 분포 기록기.
 * <p>
 * 평균은 성능 지표로 거의 쓸모가 없다. 평균 1ms 라도 100번에 한 번 200ms 가 걸리면
 * 그 시스템은 느린 시스템이다. 그래서 백분위수로 본다.
 * <p>
 * {@link Histogram} 은 값마다 저장하지 않고 로그 스케일 버킷에 세므로,
 * 수백만 건을 기록해도 메모리가 일정하고 기록 비용이 측정에 섞이지 않는다.
 */
public final class LatencyRecorder {

    private static final long MAX_TRACKABLE_NANOS = TimeUnit.SECONDS.toNanos(60);
    private static final int SIGNIFICANT_DIGITS = 3;

    private final Histogram histogram = new Histogram(MAX_TRACKABLE_NANOS, SIGNIFICANT_DIGITS);

    public void record(long nanos) {
        histogram.recordValue(Math.clamp(nanos, 0, MAX_TRACKABLE_NANOS));
    }

    public void reset() {
        histogram.reset();
    }

    public long count() {
        return histogram.getTotalCount();
    }

    public Percentiles percentiles() {
        return new Percentiles(
                histogram.getValueAtPercentile(50.0),
                histogram.getValueAtPercentile(90.0),
                histogram.getValueAtPercentile(99.0),
                histogram.getValueAtPercentile(99.9),
                histogram.getMaxValue());
    }

    /** 나노초 단위 지연 백분위수. */
    public record Percentiles(long p50, long p90, long p99, long p999, long max) {
    }
}
