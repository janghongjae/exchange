package com.exchange.simulator;

import com.exchange.engine.Command;
import com.exchange.engine.MatchingEngine;
import com.exchange.engine.Symbol;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 벤치마크 하네스 자체가 제대로 도는지 보는 빠른 테스트.
 * <p>
 * 측정 코드가 조용히 망가져 있으면 숫자는 나오는데 의미가 없다.
 * 실제 측정({@code ./gradlew :simulator:benchmark})은 느리고 환경을 타므로 일반 테스트에서 뺀다.
 */
class EngineBenchmarkTest {

    @Test
    @DisplayName("주문 흐름 생성기는 같은 시드로 같은 흐름을 만든다")
    void flowIsReproducible() {
        List<Command> first = new OrderFlowGenerator(42L).generate(500);
        List<Command> second = new OrderFlowGenerator(42L).generate(500);

        assertThat(second).isEqualTo(first);
        assertThat(first).hasSize(500);
    }

    @Test
    @DisplayName("주문 흐름은 쌓이는 주문과 체결되는 주문이 섞여 있다")
    void flowProducesBothRestingAndMatchingOrders() {
        MatchingEngine engine = new MatchingEngine(Symbol.of("KRW-BTC", "BTC", "KRW", 0, 8));
        int trades = 0;
        for (Command command : new OrderFlowGenerator(7L).generate(5_000)) {
            trades += engine.apply(command).stream()
                    .filter(event -> event instanceof com.exchange.engine.EngineEvent.TradeExecuted)
                    .count();
        }

        assertThat(trades).as("체결이 없으면 매칭 경로를 재지 못한다").isGreaterThan(100);
        assertThat(engine.restingOrderCount()).as("호가창이 비면 탐색 비용이 드러나지 않는다").isPositive();
    }

    @Test
    @DisplayName("지연 기록기는 백분위수를 제대로 돌려준다")
    void recorderReportsPercentiles() {
        LatencyRecorder recorder = new LatencyRecorder();
        for (int i = 1; i <= 1_000; i++) {
            recorder.record(i * 1_000L);
        }

        LatencyRecorder.Percentiles percentiles = recorder.percentiles();
        assertThat(recorder.count()).isEqualTo(1_000);
        assertThat(percentiles.p50()).isBetween(495_000L, 505_000L);
        assertThat(percentiles.p99()).isBetween(985_000L, 995_000L);
        assertThat(percentiles.max()).isBetween(999_000L, 1_001_000L);
    }

    @Test
    @DisplayName("결과를 표로 만들면 환경 정보가 함께 들어간다")
    void reportCarriesEnvironment() {
        LatencyRecorder recorder = new LatencyRecorder();
        recorder.record(1_500L);

        BenchmarkReport report = new BenchmarkReport();
        report.add(BenchmarkResult.named("샘플")
                .operations(1_000)
                .elapsedNanos(1_000_000_000L)
                .latency(recorder.percentiles())
                .note("비고", "테스트")
                .build());

        String markdown = report.toMarkdown();
        assertThat(markdown).contains("측정 환경", "JVM", "샘플", "1.5 µs");
        assertThat(report.results()).singleElement()
                .satisfies(result -> assertThat(result.throughputPerSecond()).isEqualTo(1_000.0));
    }

    @Test
    @DisplayName("처리량·지연 표기가 단위에 맞게 바뀐다")
    void formattingPicksReadableUnits() {
        assertThat(BenchmarkReport.formatNanos(850L)).isEqualTo("850 ns");
        assertThat(BenchmarkReport.formatNanos(12_300L)).isEqualTo("12.3 µs");
        assertThat(BenchmarkReport.formatNanos(4_500_000L)).isEqualTo("4.50 ms");
        assertThat(BenchmarkReport.formatThroughput(2_500_000)).isEqualTo("2.5M/s");
        assertThat(BenchmarkReport.formatThroughput(12_345)).isEqualTo("12K/s");
    }
}
