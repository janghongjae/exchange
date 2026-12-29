package com.exchange.trading.application;

import com.exchange.engine.Command;
import com.exchange.engine.EngineEvent;
import com.exchange.trading.domain.TradingSymbol;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.LongConsumer;
import java.util.function.LongSupplier;

/**
 * 원장 반영을 전담하는 스레드 하나와 그 앞의 큐.
 *
 * <h2>왜 한 스레드인가</h2>
 * 여러 스레드로 나누는 것을 먼저 따져 봤다. 나누려면 동시에 처리할 명령들이
 * 서로 다른 계정을 건드려야 하는데, <b>모든 체결이 거래소 수수료 계정 두 개를 공유한다.</b>
 * 실제 주문 흐름을 재어 보니 원장을 움직이는 명령의 79%가 체결을 포함했고,
 * 이웃한 명령 쌍 중 독립적인 것은 26%뿐이었다.
 * 암달의 법칙으로 환산하면 스레드를 무한히 늘려도 <b>1.36배</b>가 끝이다.
 * 순서 보장과 체크포인트가 복잡해지는 대가에 비해 얻는 것이 너무 적다.
 *
 * <h2>대신 묶는다</h2>
 * 그룹 커밋과 같은 발상이다. 큐에 쌓인 명령을 한 번에 꺼내 <b>하나의 트랜잭션</b>으로 반영한다.
 * 트랜잭션 시작·커밋, 잔고 잠금, 체크포인트 전진이 묶음당 한 번이 되고,
 * 같은 계정을 여러 번 건드리면 잔고 갱신이 하나로 합쳐진다.
 * 묶음이 커질수록 명령당 비용이 줄어들며, 병렬화와 달리 상한이 없다.
 * <p>
 * 부하가 없으면 묶음은 1이 된다. 일부러 기다리지 않기 때문에 한가할 때 지연이 늘지 않는다.
 */
final class ProjectionPipeline implements AutoCloseable {

    private static final long POLL_MILLIS = 50;

    /**
     * 큐에 이만큼 쌓였을 때만 묶는다.
     * <p>
     * 묶으면 트랜잭션·잠금·체크포인트 비용이 나뉘지만, 대신 한 트랜잭션이 더 많은 잔고 행을
     * 더 오래 잡는다. 주문을 넣는 쪽도 같은 행을 잠그므로 그만큼 경합이 늘어난다.
     * <p>
     * 측정해 보니 <b>이 둘의 균형이 부하에 따라 뒤집혔다.</b> 4스레드에서는 묶는 쪽이 11% 느렸고
     * (428 → 380/s), 16스레드에서는 6% 빨랐다(768 → 815/s).
     * 그래서 큐가 얕으면 묶지 않는다 — 한가할 때 손해 보지 않는 것이 먼저다.
     */
    private static final int BATCH_THRESHOLD = 8;

    private final TradingSymbol symbol;
    private final EventProjection projection;
    private final LongConsumer awaitDurable;
    private final LongSupplier durableSequence;
    private final int maxBatchSize;

    private final LinkedBlockingQueue<Unit> queue = new LinkedBlockingQueue<>();
    private final Thread worker;

    private volatile boolean running = true;
    private volatile RuntimeException haltReason;

    private record Unit(ProjectedCommand work, CompletableFuture<Void> done) {
    }

    ProjectionPipeline(TradingSymbol symbol, EventProjection projection,
                       LongConsumer awaitDurable, LongSupplier durableSequence, int maxBatchSize) {
        this.symbol = symbol;
        this.projection = projection;
        this.awaitDurable = awaitDurable;
        this.durableSequence = durableSequence;
        this.maxBatchSize = maxBatchSize;
        this.worker = new Thread(this::run, "projector-" + symbol.id());
        this.worker.setDaemon(true);
        this.worker.start();
    }

    /** 엔진 스레드가 순서대로 넣는다. 큐가 FIFO 이므로 묶음 안의 순서도 시퀀스 순서가 된다. */
    CompletableFuture<Void> submit(Command command, List<EngineEvent> events) {
        CompletableFuture<Void> done = new CompletableFuture<>();
        if (!running) {
            done.completeExceptionally(haltFailure());
            return done;
        }
        queue.add(new Unit(new ProjectedCommand(command, events), done));
        return done;
    }

    /** 지금까지 넣은 것이 모두 반영될 때까지 기다린다. 스냅샷 전에 쓰는 배리어다. */
    void drain() {
        CompletableFuture<Void> marker = new CompletableFuture<>();
        queue.add(new Unit(null, marker));
        marker.join();
    }

    private void run() {
        // 아직 디스크에 내려가지 않아 이번 묶음에서 빠진 것들. 다음 묶음의 맨 앞이 된다.
        List<Unit> carried = new ArrayList<>();
        while (running || !queue.isEmpty() || !carried.isEmpty()) {
            List<Unit> batch = new ArrayList<>(maxBatchSize);
            try {
                batch.addAll(carried);
                carried.clear();
                if (batch.isEmpty()) {
                    Unit first = queue.poll(POLL_MILLIS, TimeUnit.MILLISECONDS);
                    if (first == null) {
                        continue;
                    }
                    batch.add(first);
                }
                // 큐가 깊을 때만 묶는다. 얕으면 하나씩 처리해 잠금 경합을 늘리지 않는다.
                if (queue.size() + batch.size() >= BATCH_THRESHOLD) {
                    queue.drainTo(batch, maxBatchSize - batch.size());
                }
                carried.addAll(processBatch(batch));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                failAll(batch, haltFailure());
                return;
            }
        }
    }

    /**
     * 묶음에서 <b>이미 디스크에 내려간 부분까지만</b> 반영하고, 나머지는 돌려준다.
     * <p>
     * 묶음 전체가 내려갈 때까지 기다리면 그동안 DB 를 놀린다. {@code fsync} 와 DB 작업이
     * 겹치지 않아 처리량이 오히려 떨어진다 — 실제로 떨어지는 것을 측정으로 확인했다.
     * 내려간 만큼만 가져가면 둘이 겹쳐 돌아간다.
     * <p>
     * 아무것도 내려가지 않았다면 맨 앞 하나는 기다린다. 그래야 진행이 멈추지 않는다.
     *
     * @return 아직 내려가지 않아 다음으로 미룬 것들
     */
    private List<Unit> processBatch(List<Unit> batch) {
        long durable = durableSequence.getAsLong();
        if (firstWork(batch) > durable) {
            // 맨 앞조차 아직이다. 그것만 기다리면 보통 뒤의 여러 건도 함께 내려와 있다.
            awaitDurable.accept(firstWork(batch));
            durable = durableSequence.getAsLong();
        }

        List<Unit> ready = new ArrayList<>(batch.size());
        List<Unit> deferred = new ArrayList<>();
        for (Unit unit : batch) {
            if (deferred.isEmpty() && (unit.work() == null || unit.work().sequence() <= durable)) {
                ready.add(unit);
            } else {
                // 한 번 미루면 그 뒤는 전부 미룬다. 순서가 뒤집히면 안 되기 때문이다.
                deferred.add(unit);
            }
        }

        List<ProjectedCommand> work = new ArrayList<>(ready.size());
        for (Unit unit : ready) {
            if (unit.work() != null) {
                work.add(unit.work());
            }
        }

        if (!work.isEmpty()) {
            try {
                projection.project(symbol, work);
            } catch (RuntimeException e) {
                // 묶음이 통째로 실패했다. 한 명령의 문제로 나머지를 말려들게 하지 않기 위해
                // 하나씩 다시 시도해 진짜 실패한 것만 가려낸다.
                retryIndividually(ready);
                return deferred;
            }
        }
        ready.forEach(unit -> unit.done().complete(null));
        return deferred;
    }

    /** 묶음에서 첫 실제 작업의 시퀀스. 배리어만 있으면 0 이라 기다리지 않는다. */
    private long firstWork(List<Unit> batch) {
        for (Unit unit : batch) {
            if (unit.work() != null) {
                return unit.work().sequence();
            }
        }
        return 0L;
    }

    private void retryIndividually(List<Unit> batch) {
        for (Unit unit : batch) {
            if (unit.work() == null) {
                unit.done().complete(null);
                continue;
            }
            try {
                awaitDurable.accept(unit.work().sequence());
                projection.project(symbol, List.of(unit.work()));
                unit.done().complete(null);
            } catch (RuntimeException e) {
                unit.done().completeExceptionally(e);
            }
        }
    }

    private void failAll(List<Unit> batch, RuntimeException cause) {
        batch.forEach(unit -> unit.done().completeExceptionally(cause));
        List<Unit> remaining = new ArrayList<>();
        queue.drainTo(remaining);
        remaining.forEach(unit -> unit.done().completeExceptionally(cause));
    }

    private RuntimeException haltFailure() {
        RuntimeException reason = haltReason;
        return reason != null ? reason
                : new IllegalStateException("원장 반영이 중단되었습니다: " + symbol.id());
    }

    /** 프로세스 급사. 큐에 남은 작업은 버리고 기다리던 쪽에 알린다. */
    void halt(String reason) {
        haltReason = new IllegalStateException(reason);
        running = false;
        List<Unit> remaining = new ArrayList<>();
        queue.drainTo(remaining);
        remaining.forEach(unit -> unit.done().completeExceptionally(haltFailure()));
        worker.interrupt();
    }

    /** 정상 종료. 큐에 남은 작업을 끝내고 멈춘다. */
    @Override
    public void close() {
        running = false;
        try {
            worker.join(TimeUnit.SECONDS.toMillis(15));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (worker.isAlive()) {
            worker.interrupt();
        }
    }
}
