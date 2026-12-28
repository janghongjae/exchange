package com.exchange.wal;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 그룹 커밋이 지켜야 하는 것은 둘이다.
 * <ol>
 *   <li><b>약속을 깨지 않는다</b> — {@code awaitDurable} 이 돌아왔다면 그 명령은 디스크에 있다.</li>
 *   <li><b>묶는다</b> — {@code fsync} 가 도는 동안 도착한 명령들이 한 번의 {@code fsync} 로 끝난다.</li>
 * </ol>
 */
class GroupCommitSyncerTest {

    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS)
    @DisplayName("디스크에 내려가기 전에는 기다리는 쪽이 풀려나지 않는다")
    void awaitBlocksUntilSynced() throws Exception {
        CountDownLatch syncStarted = new CountDownLatch(1);
        CountDownLatch releaseSync = new CountDownLatch(1);

        try (GroupCommitSyncer syncer = new GroupCommitSyncer(() -> {
            syncStarted.countDown();
            await(releaseSync);
        }, "test")) {

            syncer.recordWritten(1);
            assertThat(syncStarted.await(5, TimeUnit.SECONDS)).isTrue();

            try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
                Future<?> waiter = pool.submit(() -> syncer.awaitDurable(1));

                assertThatThrownBy(() -> waiter.get(500, TimeUnit.MILLISECONDS))
                        .as("fsync 가 끝나지 않았는데 호출자를 풀어 주면 약속이 깨진다")
                        .isInstanceOf(TimeoutException.class);

                releaseSync.countDown();
                waiter.get(10, TimeUnit.SECONDS);
            }
        }
    }

    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS)
    @DisplayName("fsync 가 도는 동안 쌓인 명령은 다음 한 번으로 함께 내려간다")
    void commandsArrivingDuringSyncShareTheNextFsync() throws Exception {
        AtomicInteger syncCount = new AtomicInteger();
        CountDownLatch firstSyncStarted = new CountDownLatch(1);
        CountDownLatch releaseFirstSync = new CountDownLatch(1);

        try (GroupCommitSyncer syncer = new GroupCommitSyncer(() -> {
            if (syncCount.incrementAndGet() == 1) {
                firstSyncStarted.countDown();
                await(releaseFirstSync);
            }
        }, "test")) {

            syncer.recordWritten(1);
            assertThat(firstSyncStarted.await(5, TimeUnit.SECONDS)).isTrue();

            // 첫 fsync 가 도는 동안 200건이 더 도착한다
            for (int sequence = 2; sequence <= 201; sequence++) {
                syncer.recordWritten(sequence);
            }
            releaseFirstSync.countDown();

            syncer.awaitDurable(201);

            assertThat(syncCount.get())
                    .as("201건이 두 번의 fsync 로 끝나야 한다. 건마다 걸면 201번이다")
                    .isEqualTo(2);
        }
    }

    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS)
    @DisplayName("이미 내려간 번호는 기다리지 않고 통과한다")
    void alreadyDurableSequencePassesImmediately() {
        try (GroupCommitSyncer syncer = new GroupCommitSyncer(() -> { }, "test")) {
            syncer.recordWritten(10);
            syncer.awaitDurable(10);
            syncer.awaitDurable(3);
        }
    }

    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS)
    @DisplayName("스냅샷이 담아 간 구간은 WAL 을 비워도 기다릴 필요가 없다")
    void snapshotMarksRangeDurable() {
        CountDownLatch neverRelease = new CountDownLatch(1);
        try (GroupCommitSyncer syncer = new GroupCommitSyncer(() -> await(neverRelease), "test")) {
            syncer.recordWritten(50);
            syncer.markDurable(50);

            syncer.awaitDurable(50);
        } finally {
            neverRelease.countDown();
        }
    }

    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS)
    @DisplayName("동기화가 실패하면 기다리던 쪽에 그대로 알린다")
    void syncFailureIsReportedToWaiters() {
        try (GroupCommitSyncer syncer = new GroupCommitSyncer(() -> {
            throw new WalException("디스크가 가득 찼습니다");
        }, "test")) {

            syncer.recordWritten(1);

            assertThatThrownBy(() -> syncer.awaitDurable(1))
                    .as("실패를 숨기고 성공한 척하면 응답한 주문이 사라질 수 있다")
                    .isInstanceOf(WalException.class)
                    .hasMessageContaining("실패");
        }
    }

    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS)
    @DisplayName("급사하면 기다리던 쪽이 영원히 멈추지 않고 깨어난다")
    void abortWakesWaiters() throws Exception {
        CountDownLatch neverRelease = new CountDownLatch(1);
        GroupCommitSyncer syncer = new GroupCommitSyncer(() -> await(neverRelease), "test");
        try {
            syncer.recordWritten(1);

            try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
                Future<?> waiter = pool.submit(() -> syncer.awaitDurable(1));
                TimeUnit.MILLISECONDS.sleep(100);
                syncer.abort("프로세스가 멈췄습니다");

                assertThatThrownBy(() -> waiter.get(10, TimeUnit.SECONDS))
                        .hasRootCauseInstanceOf(WalException.class);
            }
        } finally {
            neverRelease.countDown();
            syncer.close();
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
