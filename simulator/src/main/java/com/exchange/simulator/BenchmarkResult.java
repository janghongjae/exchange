package com.exchange.simulator;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 측정 결과 한 줄.
 *
 * @param operations 측정 구간에서 처리한 연산 수 (워밍업 제외)
 * @param elapsedNanos 측정 구간의 벽시계 시간
 */
public record BenchmarkResult(String name,
                              long operations,
                              long elapsedNanos,
                              LatencyRecorder.Percentiles latency,
                              Map<String, String> notes) {

    public BenchmarkResult {
        notes = Map.copyOf(notes == null ? Map.of() : notes);
    }

    public static Builder named(String name) {
        return new Builder(name);
    }

    /** 표본이 하나뿐인 측정(복구처럼 한 번만 일어나는 일)인지. */
    public boolean singleSample() {
        return "true".equals(notes.get("단일 표본"));
    }

    /** 초당 처리량. */
    public double throughputPerSecond() {
        return elapsedNanos == 0 ? 0 : operations * 1_000_000_000.0 / elapsedNanos;
    }

    public static final class Builder {
        private final String name;
        private final Map<String, String> notes = new LinkedHashMap<>();
        private long operations;
        private long elapsedNanos;
        private LatencyRecorder.Percentiles latency;

        private Builder(String name) {
            this.name = name;
        }

        public Builder operations(long operations) {
            this.operations = operations;
            return this;
        }

        public Builder elapsedNanos(long elapsedNanos) {
            this.elapsedNanos = elapsedNanos;
            return this;
        }

        public Builder latency(LatencyRecorder.Percentiles latency) {
            this.latency = latency;
            return this;
        }

        public Builder note(String key, String value) {
            notes.put(key, value);
            return this;
        }

        public BenchmarkResult build() {
            return new BenchmarkResult(name, operations, elapsedNanos, latency, notes);
        }
    }
}
