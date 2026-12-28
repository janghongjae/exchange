package com.exchange.simulator;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 측정 결과를 사람이 읽을 수 있는 표로 만든다.
 * <p>
 * 숫자만 적힌 벤치마크는 믿을 수 없다. 어떤 기계에서, 무엇을 포함해서,
 * 어떤 방법으로 쟀는지가 함께 있어야 의미가 생긴다. 그래서 환경 정보를 항상 같이 적는다.
 */
public final class BenchmarkReport {

    private final List<BenchmarkResult> results = new ArrayList<>();

    public void add(BenchmarkResult result) {
        results.add(result);
    }

    public List<BenchmarkResult> results() {
        return List.copyOf(results);
    }

    public String toMarkdown() {
        StringBuilder sb = new StringBuilder();
        sb.append("# 성능 측정\n\n");
        sb.append("`./gradlew :simulator:benchmark` 로 다시 만들 수 있다.\n\n");
        sb.append(environmentSection());
        sb.append("\n## 결과\n\n");
        sb.append("| 측정 | 처리량 | p50 | p90 | p99 | p99.9 | 최대 |\n");
        sb.append("|------|--------|-----|-----|-----|-------|------|\n");

        for (BenchmarkResult result : results) {
            LatencyRecorder.Percentiles p = result.latency();
            if (result.singleSample()) {
                // 표본이 하나면 백분위수는 의미가 없다. 숫자를 늘어놓아 있는 척하지 않는다.
                sb.append("| %s | %s | — | — | — | — | %s |\n".formatted(
                        result.name(), formatThroughput(result.throughputPerSecond()),
                        formatNanos(p.max())));
                continue;
            }
            sb.append("| %s | %s | %s | %s | %s | %s | %s |\n".formatted(
                    result.name(),
                    formatThroughput(result.throughputPerSecond()),
                    formatNanos(p.p50()), formatNanos(p.p90()),
                    formatNanos(p.p99()), formatNanos(p.p999()), formatNanos(p.max())));
        }

        sb.append("\n## 측정 조건\n\n");
        for (BenchmarkResult result : results) {
            if (result.notes().isEmpty()) {
                continue;
            }
            sb.append("**%s** — ".formatted(result.name()));
            List<String> parts = new ArrayList<>();
            for (Map.Entry<String, String> note : result.notes().entrySet()) {
                parts.add("%s: %s".formatted(note.getKey(), note.getValue()));
            }
            sb.append(String.join(", ", parts)).append("  \n");
        }
        return sb.toString();
    }

    private String environmentSection() {
        Runtime runtime = Runtime.getRuntime();
        return """
                ## 측정 환경

                | 항목 | 값 |
                |------|-----|
                | 측정일 | %s |
                | CPU | %s, 논리 코어 %d개 |
                | OS | %s %s |
                | JVM | %s %s |
                | 힙 | %d MB |
                """.formatted(
                LocalDate.now(),
                System.getProperty("os.arch"),
                runtime.availableProcessors(),
                System.getProperty("os.name"), System.getProperty("os.version"),
                System.getProperty("java.vm.name"), System.getProperty("java.version"),
                runtime.maxMemory() / 1024 / 1024);
    }

    public void writeTo(Path path) {
        try {
            Files.createDirectories(path.getParent());
            Files.writeString(path, toMarkdown());
        } catch (IOException e) {
            throw new IllegalStateException("측정 결과를 쓸 수 없습니다: " + path, e);
        }
    }

    public void printTo(Appendable out) {
        try {
            out.append(toMarkdown());
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    static String formatThroughput(double perSecond) {
        if (perSecond >= 1_000_000) {
            return "%.1fM/s".formatted(perSecond / 1_000_000);
        }
        if (perSecond >= 1_000) {
            return "%,.0fK/s".formatted(perSecond / 1_000);
        }
        return "%,.0f/s".formatted(perSecond);
    }

    static String formatNanos(long nanos) {
        if (nanos >= 1_000_000_000L) {
            return "%.2f s".formatted(nanos / 1_000_000_000.0);
        }
        if (nanos >= 1_000_000L) {
            return "%.2f ms".formatted(nanos / 1_000_000.0);
        }
        if (nanos >= 1_000L) {
            return "%.1f µs".formatted(nanos / 1_000.0);
        }
        return "%d ns".formatted(nanos);
    }

    @Override
    public String toString() {
        return String.join(System.lineSeparator(), results.stream()
                .map(r -> "%s: %s, p99 %s".formatted(r.name(),
                        formatThroughput(r.throughputPerSecond()), formatNanos(r.latency().p99())))
                .toList());
    }

    static {
        Locale.setDefault(Locale.Category.FORMAT, Locale.US);
    }
}
