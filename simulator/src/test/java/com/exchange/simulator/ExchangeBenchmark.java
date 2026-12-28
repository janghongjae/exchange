package com.exchange.simulator;

import com.exchange.engine.Command;
import com.exchange.engine.MatchingEngine;
import com.exchange.ledger.adapter.jdbc.JdbcLedgerRepository;
import com.exchange.ledger.application.LedgerService;
import com.exchange.ledger.domain.Assets;
import com.exchange.ledger.domain.EntryRef;
import com.exchange.ledger.domain.Money;
import com.exchange.ledger.testsupport.PostgresSupport;
import com.exchange.trading.adapter.jdbc.JdbcCheckpointStore;
import com.exchange.trading.adapter.jdbc.JdbcOrderRepository;
import com.exchange.trading.application.EngineRegistry;
import com.exchange.trading.application.JournalConfig;
import com.exchange.trading.application.LedgerProjector;
import com.exchange.trading.application.OrderValidationException;
import com.exchange.trading.application.PlaceOrderCommand;
import com.exchange.trading.application.TradingService;
import com.exchange.trading.domain.SymbolRegistry;
import com.exchange.wal.RecoveredState;
import com.exchange.wal.SymbolJournal;
import com.exchange.wal.SyncPolicy;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.io.TempDir;

import javax.sql.DataSource;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 성능 측정. {@code ./gradlew :simulator:benchmark} 로 돌린다.
 *
 * <h2>무엇을 재는가</h2>
 * 네 층을 따로 잰다. 전체 숫자 하나만 있으면 느릴 때 어디가 느린지 알 수 없기 때문이다.
 * <ol>
 *   <li>매칭 엔진 단독 — 메모리에서 호가를 맞추는 순수 비용</li>
 *   <li>WAL 기록 — {@code fsync} 를 켰을 때와 껐을 때</li>
 *   <li>복구 — 저널에서 호가창을 되살리는 데 걸리는 시간</li>
 *   <li>전체 스택 — 자금 잠금(DB) + WAL + 매칭 + 원장 반영(DB)</li>
 * </ol>
 *
 * <h2>측정의 한계 — 숫자를 읽기 전에</h2>
 * <ul>
 *   <li><b>closed loop 이다.</b> 스레드가 응답을 받아야 다음 주문을 낸다.
 *       따라서 여기서 나오는 지연은 <b>서비스 시간</b>이지 실제 사용자가 겪는 응답 시간이 아니다.
 *       시스템이 밀리면 주입 속도도 함께 느려지므로(coordinated omission),
 *       과부하 상태의 체감 지연은 이 숫자보다 나쁘다.</li>
 *   <li>노트북 한 대에서 쟀다. 클라이언트·서버·DB 가 같은 기계에서 자원을 나눠 쓴다.</li>
 *   <li>측정 시계 호출 비용을 함께 적어 둔다. 마이크로초 아래 구간에서는 무시할 수 없다.</li>
 * </ul>
 */
@Tag("benchmark")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class ExchangeBenchmark {

    private static final BenchmarkReport REPORT = new BenchmarkReport();
    private static final Path REPORT_PATH = Path.of("docs", "benchmarks.md");

    private static final int ENGINE_WARMUP = 300_000;
    private static final int ENGINE_MEASURE = 1_000_000;
    private static final int WAL_SYNC_MEASURE = 20_000;
    private static final int WAL_NOSYNC_MEASURE = 300_000;
    private static final int RECOVERY_COMMANDS = 500_000;
    private static final int STACK_THREADS = 4;
    private static final int STACK_WARMUP_PER_THREAD = 150;
    private static final int STACK_MEASURE_PER_THREAD = 1_500;

    @TempDir
    Path workDirectory;

    @Test
    @Order(1)
    @DisplayName("매칭 엔진 단독")
    void engineThroughput() {
        long clockOverhead = BenchmarkSupport.measureClockOverheadNanos(200_000);

        // JIT 가 자리 잡을 때까지 버리는 구간
        MatchingEngine warmupEngine = new MatchingEngine(BenchmarkSupport.KRW_BTC.engine());
        for (Command command : new OrderFlowGenerator(1L).generate(ENGINE_WARMUP)) {
            warmupEngine.apply(command);
            warmupEngine.drainBookChanges();
        }

        List<Command> commands = new OrderFlowGenerator(2L).generate(ENGINE_MEASURE);
        MatchingEngine engine = new MatchingEngine(BenchmarkSupport.KRW_BTC.engine());
        LatencyRecorder latency = new LatencyRecorder();

        long start = System.nanoTime();
        for (Command command : commands) {
            long began = System.nanoTime();
            engine.apply(command);
            engine.drainBookChanges();
            latency.record(System.nanoTime() - began);
        }
        long elapsed = System.nanoTime() - start;

        REPORT.add(BenchmarkResult.named("매칭 엔진 단독")
                .operations(ENGINE_MEASURE)
                .elapsedNanos(elapsed)
                .latency(latency.percentiles())
                .note("명령 수", "%,d (워밍업 %,d 별도)".formatted(ENGINE_MEASURE, ENGINE_WARMUP))
                .note("호가창 잔량", "%,d건".formatted(engine.restingOrderCount()))
                .note("시계 호출 비용", BenchmarkReport.formatNanos(clockOverhead))
                .note("포함", "매칭 + 델타 생성, 디스크·DB 없음")
                .build());

        assertThat(engine.restingOrderCount()).isPositive();
    }

    @Test
    @Order(2)
    @DisplayName("WAL 기록 — fsync 켬")
    void walAppendWithFsync() {
        measureWalAppend(SyncPolicy.ALWAYS, WAL_SYNC_MEASURE, "WAL 기록 (fsync 매 건)");
    }

    @Test
    @Order(3)
    @DisplayName("WAL 기록 — fsync 끔")
    void walAppendWithoutFsync() {
        measureWalAppend(SyncPolicy.NEVER, WAL_NOSYNC_MEASURE, "WAL 기록 (fsync 없음)");
    }

    private void measureWalAppend(SyncPolicy policy, int count, String name) {
        Path directory = workDirectory.resolve("wal-" + policy);
        List<Command> commands = new OrderFlowGenerator(3L).generate(count + 2_000);
        LatencyRecorder latency = new LatencyRecorder();

        try (SymbolJournal journal = SymbolJournal.open(directory, "KRW-BTC", policy)) {
            for (int i = 0; i < 2_000; i++) {
                journal.append(commands.get(i));
            }

            long start = System.nanoTime();
            for (int i = 2_000; i < commands.size(); i++) {
                long began = System.nanoTime();
                journal.append(commands.get(i));
                latency.record(System.nanoTime() - began);
            }
            long elapsed = System.nanoTime() - start;

            REPORT.add(BenchmarkResult.named(name)
                    .operations(count)
                    .elapsedNanos(elapsed)
                    .latency(latency.percentiles())
                    .note("레코드 수", "%,d".formatted(count))
                    .note("포함", policy == SyncPolicy.ALWAYS
                            ? "직렬화 + 파일 쓰기 + fsync"
                            : "직렬화 + 파일 쓰기 (OS 페이지 캐시까지)")
                    .build());
        }
        assertThat(latency.count()).isEqualTo(count);
    }

    @Test
    @Order(4)
    @DisplayName("복구 — 저널에서 호가창 되살리기")
    void recoveryFromJournal() {
        Path directory = workDirectory.resolve("recovery");
        List<Command> commands = new OrderFlowGenerator(4L).generate(RECOVERY_COMMANDS);

        MatchingEngine original = new MatchingEngine(BenchmarkSupport.KRW_BTC.engine());
        // 저널을 만드는 비용은 측정 대상이 아니므로 fsync 를 끄고 빠르게 쌓는다
        try (SymbolJournal journal = SymbolJournal.open(directory, "KRW-BTC", SyncPolicy.NEVER)) {
            for (Command command : commands) {
                journal.append(command);
                original.apply(command);
                original.drainBookChanges();
            }
        }

        long start = System.nanoTime();
        MatchingEngine recovered;
        int replayed;
        try (SymbolJournal journal = SymbolJournal.open(directory, "KRW-BTC", SyncPolicy.NEVER)) {
            RecoveredState state = journal.recover();
            recovered = state.findSnapshot()
                    .map(snapshot -> MatchingEngine.restoredFrom(BenchmarkSupport.KRW_BTC.engine(), snapshot))
                    .orElseGet(() -> new MatchingEngine(BenchmarkSupport.KRW_BTC.engine()));
            state.commands().forEach(command -> {
                recovered.apply(command);
                recovered.drainBookChanges();
            });
            replayed = state.commands().size();
        }
        long elapsed = System.nanoTime() - start;

        LatencyRecorder latency = new LatencyRecorder();
        latency.record(elapsed);

        REPORT.add(BenchmarkResult.named("복구 (스냅샷 없이 전량 재생)")
                .operations(replayed)
                .elapsedNanos(elapsed)
                .latency(latency.percentiles())
                .note("단일 표본", "true")
                .note("재생 명령 수", "%,d".formatted(replayed))
                .note("총 복구 시간", BenchmarkReport.formatNanos(elapsed))
                .note("포함", "WAL 읽기 + CRC 검증 + 역직렬화 + 전량 재적용")
                .build());

        assertThat(recovered.snapshot())
                .as("복구된 상태가 원본과 달라지면 측정이 무의미하다")
                .isEqualTo(original.snapshot());
    }

    @Test
    @Order(5)
    @DisplayName("엔진 + WAL 파이프라인 — fsync 켬")
    void pipelineWithFsync() {
        measurePipeline(SyncPolicy.ALWAYS, "엔진 + WAL (DB 없음, fsync 매 건)", 3_000);
    }

    @Test
    @Order(6)
    @DisplayName("엔진 + WAL 파이프라인 — fsync 끔")
    void pipelineWithoutFsync() {
        measurePipeline(SyncPolicy.NEVER, "엔진 + WAL (DB 없음, fsync 없음)", 100_000);
    }

    /**
     * 단일 스레드에서는 묶을 상대가 없다. 그룹 커밋이 저부하에서 지연을 늘리지 않는지 확인한다.
     * 일부러 기다렸다가 묶는 방식이었다면 여기서 지연이 늘었을 것이다.
     */
    @Test
    @Order(6)
    @DisplayName("엔진 + WAL 파이프라인 — 그룹 커밋, 단일 스레드")
    void pipelineWithGroupCommitSingleThread() {
        measurePipeline(SyncPolicy.GROUP, "엔진 + WAL (DB 없음, 그룹 커밋·단일 스레드)", 3_000);
    }

    /**
     * DB 를 뺀 파이프라인. 엔진 스레드가 WAL 기록까지 직렬로 처리하는 구간만 남긴다.
     * <p>
     * 전체 스택 숫자만 보면 무엇이 병목인지 알 수 없다. 이 측정과 비교해야
     * 엔진·WAL 때문인지 DB 때문인지 가려진다.
     */
    private void measurePipeline(SyncPolicy policy, String name, int count) {
        Path directory = workDirectory.resolve("pipeline-" + policy);
        List<OrderFlowGenerator.OrderIntent> intents =
                new OrderFlowGenerator(5L).generateIntents(count + 500);
        AtomicLong orderId = new AtomicLong();
        LatencyRecorder latency = new LatencyRecorder();

        try (SymbolJournal journal = SymbolJournal.open(directory, "KRW-BTC", policy);
             com.exchange.trading.application.SymbolEngine engine =
                     new com.exchange.trading.application.SymbolEngine(
                             BenchmarkSupport.KRW_BTC,
                             (symbol, command, events) -> { /* 원장 반영 없이 파이프라인만 잰다 */ },
                             journal, Integer.MAX_VALUE, policy)) {

            for (int i = 0; i < 500; i++) {
                submit(engine, orderId, intents.get(i));
            }

            long start = System.nanoTime();
            for (int i = 500; i < intents.size(); i++) {
                long began = System.nanoTime();
                submit(engine, orderId, intents.get(i));
                latency.record(System.nanoTime() - began);
            }
            long elapsed = System.nanoTime() - start;

            REPORT.add(BenchmarkResult.named(name)
                    .operations(count)
                    .elapsedNanos(elapsed)
                    .latency(latency.percentiles())
                    .note("주문 수", "%,d (워밍업 500 별도)".formatted(count))
                    .note("포함", "WAL" + (policy == SyncPolicy.ALWAYS ? "(fsync)" : "")
                            + " + 매칭 + 델타 생성. 원장·주문 저장소 없음")
                    .note("주입 방식", "단일 스레드 closed loop")
                    .build());
        }
        assertThat(latency.count()).isEqualTo(count);
    }

    private void submit(com.exchange.trading.application.SymbolEngine engine,
                        AtomicLong orderId, OrderFlowGenerator.OrderIntent intent) {
        long id = orderId.incrementAndGet();
        engine.submit(sequence -> new Command.PlaceOrder(sequence, 1_800_000_000_000_000L + sequence,
                id, "c-" + id, intent.userId(), intent.side(),
                com.exchange.engine.OrderType.LIMIT, com.exchange.engine.TimeInForce.GTC,
                intent.price(), intent.quantity()));
    }

    @Test
    @Order(7)
    @DisplayName("전체 스택 — fsync 켬")
    void fullStackWithFsync() {
        measureFullStack(SyncPolicy.ALWAYS, STACK_THREADS, "전체 스택 (fsync 매 건, 4스레드)");
    }

    @Test
    @Order(8)
    @DisplayName("전체 스택 — 그룹 커밋")
    void fullStackWithGroupCommit() {
        measureFullStack(SyncPolicy.GROUP, STACK_THREADS, "전체 스택 (그룹 커밋, 4스레드)");
    }

    /**
     * 그룹 커밋은 동시 요청이 있어야 묶인다. 스레드를 늘리면 묶음이 커져 처리량이 따라 오른다.
     * 같은 조건에서 건마다 fsync 하는 쪽과 비교해야 효과가 드러난다.
     */
    @Test
    @Order(9)
    @DisplayName("전체 스택 — 그룹 커밋, 16스레드")
    void fullStackWithGroupCommitManyThreads() {
        measureFullStack(SyncPolicy.GROUP, 16, "전체 스택 (그룹 커밋, 16스레드)");
    }

    @Test
    @Order(10)
    @DisplayName("전체 스택 — fsync 켬, 16스레드")
    void fullStackWithFsyncManyThreads() {
        measureFullStack(SyncPolicy.ALWAYS, 16, "전체 스택 (fsync 매 건, 16스레드)");
    }

    @Test
    @Order(11)
    @DisplayName("전체 스택 — fsync 끔")
    void fullStackWithoutFsync() {
        measureFullStack(SyncPolicy.NEVER, STACK_THREADS, "전체 스택 (fsync 없음, 4스레드)");
    }

    /**
     * 내구성을 포기했을 때의 상한. 그룹 커밋이 이 선에 얼마나 가까운지가
     * "내구성 비용을 얼마나 지웠는가"를 말해 준다.
     */
    @Test
    @Order(11)
    @DisplayName("전체 스택 — fsync 끔, 16스레드")
    void fullStackWithoutFsyncManyThreads() {
        measureFullStack(SyncPolicy.NEVER, 16, "전체 스택 (fsync 없음, 16스레드)");
    }

    private void measureFullStack(SyncPolicy policy, int threads, String name) {
        DataSource dataSource = PostgresSupport.dataSource();
        PostgresSupport.truncateAll();

        JdbcLedgerRepository ledgerRepository = new JdbcLedgerRepository(dataSource);
        LedgerService ledger = new LedgerService(ledgerRepository);
        JdbcOrderRepository orders = new JdbcOrderRepository(dataSource);
        JdbcCheckpointStore checkpoints = new JdbcCheckpointStore(dataSource);
        SymbolRegistry symbols = new SymbolRegistry(List.of(BenchmarkSupport.KRW_BTC));

        Path directory = workDirectory.resolve("stack-" + policy);
        try (EngineRegistry engines = new EngineRegistry(symbols,
                new LedgerProjector(ledger, orders, checkpoints, dataSource),
                new JournalConfig(directory, policy, 5_000))) {

            TradingService trading = new TradingService(symbols, engines, orders, ledger,
                    Clock.fixed(Instant.parse("2026-12-28T12:00:00Z"), ZoneOffset.UTC));

            for (String user : OrderFlowGenerator.users()) {
                ledger.deposit(user, Money.of(Assets.KRW, 100_000_000_000L),
                        EntryRef.of("DEPOSIT", user + "-KRW"), Instant.parse("2026-12-28T11:00:00Z"));
                ledger.deposit(user, Money.of(Assets.BTC, "1000"),
                        EntryRef.of("DEPOSIT", user + "-BTC"), Instant.parse("2026-12-28T11:00:00Z"));
            }

            AtomicLong clientOrderId = new AtomicLong();
            LatencyRecorder latency = new LatencyRecorder();
            AtomicLong accepted = new AtomicLong();

            runConcurrently(threads, threadIndex ->
                    placeOrders(trading, clientOrderId, null, accepted,
                            new OrderFlowGenerator(100L + threadIndex).generateIntents(STACK_WARMUP_PER_THREAD)));

            long start = System.nanoTime();
            runConcurrently(threads, threadIndex ->
                    placeOrders(trading, clientOrderId, latency, accepted,
                            new OrderFlowGenerator(200L + threadIndex).generateIntents(STACK_MEASURE_PER_THREAD)));
            long elapsed = System.nanoTime() - start;

            long measured = (long) threads * STACK_MEASURE_PER_THREAD;
            REPORT.add(BenchmarkResult.named(name)
                    .operations(measured)
                    .elapsedNanos(elapsed)
                    .latency(latency.percentiles())
                    .note("동시 스레드", String.valueOf(threads))
                    .note("주문 수", "%,d (워밍업 %,d 별도)".formatted(
                            measured, (long) threads * STACK_WARMUP_PER_THREAD))
                    .note("포함", "자금 잠금(DB) + WAL" + switch (policy) {
                        case ALWAYS -> "(건마다 fsync)";
                        case GROUP -> "(그룹 커밋)";
                        case NEVER -> "";
                    } + " + 매칭 + 원장 반영(DB) + 체크포인트")
                    .note("주입 방식", "closed loop — 응답을 받아야 다음 주문을 낸다")
                    .build());

            assertThat(accepted.get()).isPositive();
        }
    }

    private void placeOrders(TradingService trading, AtomicLong clientOrderId,
                             LatencyRecorder latency, AtomicLong accepted,
                             List<OrderFlowGenerator.OrderIntent> intents) {
        List<Long> myOrders = new ArrayList<>();
        for (OrderFlowGenerator.OrderIntent intent : intents) {
            try {
                // 10% 는 내가 낸 주문을 취소한다. 취소 경로도 측정에 포함된다.
                if (!myOrders.isEmpty() && ThreadLocalRandom.current().nextInt(10) == 0) {
                    long target = myOrders.remove(myOrders.size() - 1);
                    long began = System.nanoTime();
                    trading.cancel(intent.userId(), target);
                    record(latency, began);
                    continue;
                }

                long began = System.nanoTime();
                var result = trading.place(new PlaceOrderCommand(
                        "c-" + clientOrderId.incrementAndGet(), intent.userId(),
                        BenchmarkSupport.KRW_BTC.id(), intent.side(),
                        com.exchange.engine.OrderType.LIMIT, com.exchange.engine.TimeInForce.GTC,
                        intent.price(), intent.quantity()));
                record(latency, began);

                accepted.incrementAndGet();
                if (result.order().status().isResting()) {
                    myOrders.add(result.order().id());
                }
            } catch (OrderValidationException | TradingService.OrderNotFoundException ignored) {
                // 너무 작은 주문이나 이미 사라진 주문이다. 정상 동작이다.
            }
        }
    }

    private void record(LatencyRecorder latency, long began) {
        if (latency != null) {
            latency.record(System.nanoTime() - began);
        }
    }

    private void runConcurrently(int threads, java.util.function.IntConsumer work) {
        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            List<Callable<Void>> tasks = new ArrayList<>(threads);
            for (int i = 0; i < threads; i++) {
                int index = i;
                tasks.add(() -> {
                    work.accept(index);
                    return null;
                });
            }
            for (Future<Void> future : pool.invokeAll(tasks)) {
                future.get();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        } catch (java.util.concurrent.ExecutionException e) {
            throw new IllegalStateException(e.getCause());
        }
    }

    /**
     * 주문 하나가 DB 를 몇 번 왕복하는지 센다.
     * <p>
     * 지연의 대부분이 DB 라면, 줄여야 할 것은 "한 번의 쿼리를 빠르게"가 아니라 "왕복 횟수"다.
     * 어디를 고칠지 고르려면 이 숫자가 있어야 한다.
     */
    @Test
    @Order(12)
    @DisplayName("주문당 DB 왕복 횟수")
    void databaseRoundTripsPerOrder() {
        CountingDataSource counting = new CountingDataSource(PostgresSupport.dataSource());
        DataSource dataSource = counting.dataSource();
        PostgresSupport.truncateAll();

        JdbcLedgerRepository ledgerRepository = new JdbcLedgerRepository(dataSource);
        LedgerService ledger = new LedgerService(ledgerRepository);
        JdbcOrderRepository orders = new JdbcOrderRepository(dataSource);
        JdbcCheckpointStore checkpoints = new JdbcCheckpointStore(dataSource);
        SymbolRegistry symbols = new SymbolRegistry(List.of(BenchmarkSupport.KRW_BTC));

        int sampleOrders = 300;
        try (EngineRegistry engines = new EngineRegistry(symbols,
                new LedgerProjector(ledger, orders, checkpoints, dataSource),
                new JournalConfig(workDirectory.resolve("roundtrips"), SyncPolicy.NEVER, Integer.MAX_VALUE))) {

            TradingService trading = new TradingService(symbols, engines, orders, ledger,
                    Clock.fixed(Instant.parse("2026-12-28T12:00:00Z"), ZoneOffset.UTC));

            for (String user : OrderFlowGenerator.users()) {
                ledger.deposit(user, Money.of(Assets.KRW, 100_000_000_000L),
                        EntryRef.of("DEPOSIT", user + "-KRW"), Instant.parse("2026-12-28T11:00:00Z"));
                ledger.deposit(user, Money.of(Assets.BTC, "1000"),
                        EntryRef.of("DEPOSIT", user + "-BTC"), Instant.parse("2026-12-28T11:00:00Z"));
            }

            AtomicLong clientOrderId = new AtomicLong();
            AtomicLong accepted = new AtomicLong();
            // 계정 캐시가 채워진 뒤부터 센다. 첫 주문들은 계정 생성 비용이 섞인다.
            placeOrders(trading, clientOrderId, null, accepted,
                    new OrderFlowGenerator(300L).generateIntents(100));

            counting.reset();
            long start = System.nanoTime();
            placeOrders(trading, clientOrderId, null, accepted,
                    new OrderFlowGenerator(301L).generateIntents(sampleOrders));
            long elapsed = System.nanoTime() - start;

            double perOrder = counting.roundTrips() / (double) sampleOrders;

            System.out.println();
            System.out.println("--- 주문당 DB 왕복 분해 (상위 12개) ---");
            counting.topStatements(12).forEach(entry -> System.out.printf(
                    "  %5.2f회  %s%n", entry.getValue() / (double) sampleOrders, entry.getKey()));
            System.out.println();
            LatencyRecorder latency = new LatencyRecorder();
            latency.record(elapsed / sampleOrders);

            REPORT.add(BenchmarkResult.named("주문당 DB 왕복")
                    .operations(sampleOrders)
                    .elapsedNanos(elapsed)
                    .latency(latency.percentiles())
                    .note("단일 표본", "true")
                    .note("주문당 왕복", "%.1f회".formatted(perOrder))
                    .note("주문당 커넥션 대여", "%.1f회".formatted(
                            counting.connectionsBorrowed() / (double) sampleOrders))
                    .note("조건", "단일 스레드, fsync 없음 — DB 비용만 남긴다")
                    .note("세는 범위", "execute 계열만. begin/commit 은 세지 않으므로 실제 왕복은 이보다 많다")
                    .build());

            assertThat(perOrder).as("왕복이 세어지지 않으면 측정이 무의미하다").isGreaterThan(1.0);
        }
    }

    @AfterAll
    static void publishReport() {
        REPORT.writeTo(REPORT_PATH);
        System.out.println();
        System.out.println("=".repeat(70));
        REPORT.printTo(System.out);
        System.out.println("=".repeat(70));
        System.out.println("기록: " + REPORT_PATH.toAbsolutePath());
    }
}
