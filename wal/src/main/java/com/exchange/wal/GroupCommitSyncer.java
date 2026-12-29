package com.exchange.wal;

/**
 * 여러 명령의 {@code fsync} 를 하나로 묶는다.
 *
 * <h2>왜 필요한가</h2>
 * 명령마다 {@code fsync} 하면 기록 스레드가 그 시간에 묶인다.
 * 측정해 보니 이 기계에서 {@code fsync} 하나가 3.99 ms 였고, 그래서 심볼당 262/s 가 상한이었다.
 * 디스크가 느린 것이 아니라 <b>한 번에 하나씩만 맡기고 있던 것</b>이 문제였다.
 *
 * <h2>어떻게 묶는가</h2>
 * <pre>
 *   기록 스레드 ──append(디스크 쓰기만)──▶ WAL
 *        │                                 ▲
 *        │                                 │ fsync 한 번
 *        │                          [동기화 스레드]
 *        ▼
 *   awaitDurable(seq) ──── 그 번호까지 내려가면 깨어난다
 * </pre>
 * 동기화 스레드는 쉬지 않고 돈다. {@code fsync} 가 진행되는 3.99 ms 동안 도착한 명령들이
 * 그대로 다음 묶음이 되므로, <b>일부러 기다리지 않아도</b> 부하가 높을수록 묶음이 커진다.
 * 저부하에서는 묶음이 1이 되어 {@link SyncPolicy#ALWAYS} 와 같아진다 — 지연이 늘지 않는다.
 *
 * <h2>지키는 약속</h2>
 * {@link #awaitDurable(long)} 이 돌아오면 그 번호까지의 명령은 디스크에 있다.
 * 호출자에게 응답하기 전에, 그리고 <b>원장에 반영하기 전에</b> 이것을 기다려야 한다.
 * 기다리지 않으면 "원장은 움직였는데 WAL 에는 없는" 명령이 생기고,
 * 그 상태로 재시작하면 엔진과 원장이 서로 다른 이야기를 하게 된다.
 */
public final class GroupCommitSyncer implements AutoCloseable {

    private final Runnable syncAction;
    private final Thread syncThread;
    private final Object lock = new Object();

    private long lastWritten;
    private long lastSynced;
    private boolean closed;
    private RuntimeException failure;

    public GroupCommitSyncer(SymbolJournal journal, String name) {
        this(journal::sync, name);
    }

    /** 테스트가 동기화 동작을 바꿔 끼울 수 있도록 열어 둔다. */
    GroupCommitSyncer(Runnable syncAction, String name) {
        this.syncAction = syncAction;
        this.syncThread = new Thread(this::runSyncLoop, "wal-sync-" + name);
        this.syncThread.setDaemon(true);
        this.syncThread.start();
    }

    /** 기록 스레드가 명령을 쓴 직후에 부른다. */
    public void recordWritten(long sequence) {
        synchronized (lock) {
            if (sequence > lastWritten) {
                lastWritten = sequence;
            }
            lock.notifyAll();
        }
    }

    /** 지금까지 디스크에 내려간 최대 번호. 기다리지 않고 현재 상태만 본다. */
    public long durableSequence() {
        synchronized (lock) {
            return lastSynced;
        }
    }

    /** 그 번호까지 디스크에 내려갈 때까지 기다린다. */
    public void awaitDurable(long sequence) {
        synchronized (lock) {
            while (lastSynced < sequence) {
                if (failure != null) {
                    throw new WalException("WAL 동기화가 실패한 상태입니다", failure);
                }
                if (closed) {
                    throw new WalException("동기화 스레드가 종료되어 기다릴 수 없습니다: 시퀀스 " + sequence);
                }
                try {
                    lock.wait();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new WalException("동기화 대기가 중단되었습니다: 시퀀스 " + sequence, e);
                }
            }
        }
    }

    /**
     * 스냅샷처럼 저널 바깥에서 내구성을 확보한 경우, 대기 중인 쪽을 풀어 준다.
     * 스냅샷은 그 시점까지의 모든 명령을 담은 뒤 원자적으로 교체되므로 WAL 을 다시 내릴 필요가 없다.
     */
    public void markDurable(long sequence) {
        synchronized (lock) {
            if (sequence > lastSynced) {
                lastSynced = sequence;
                lock.notifyAll();
            }
        }
    }

    private void runSyncLoop() {
        while (true) {
            long target;
            synchronized (lock) {
                while (!closed && lastWritten <= lastSynced) {
                    try {
                        lock.wait();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
                if (closed) {
                    return;
                }
                // fsync 를 걸기 전에 목표를 고정한다. 그 뒤에 쓰인 것은 다음 묶음이 된다.
                target = lastWritten;
            }

            try {
                // 잠금 밖에서 내린다. 그동안 기록 스레드는 계속 쓸 수 있고, 그것이 곧 다음 묶음이다.
                syncAction.run();
            } catch (RuntimeException e) {
                synchronized (lock) {
                    failure = e;
                    lock.notifyAll();
                }
                return;
            }

            synchronized (lock) {
                if (target > lastSynced) {
                    lastSynced = target;
                }
                lock.notifyAll();
            }
        }
    }

    /** 지금까지 기록된 것을 모두 내려 대기자를 전부 풀어 준다. 정상 종료 직전에 부른다. */
    public void flushPending() {
        long target;
        synchronized (lock) {
            if (failure != null || lastWritten <= lastSynced) {
                return;
            }
            target = lastWritten;
        }
        syncAction.run();
        markDurable(target);
    }

    /** 지금까지 기록된 것을 모두 내리고 멈춘다. */
    @Override
    public void close() {
        synchronized (lock) {
            if (closed) {
                return;
            }
            closed = true;
            lock.notifyAll();
        }
        syncThread.interrupt();
        try {
            syncThread.join(5_000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** 기다리는 쪽을 전부 깨워 실패를 알린다. 급사를 흉내 낼 때 쓴다. */
    public void abort(String reason) {
        synchronized (lock) {
            closed = true;
            failure = new WalException(reason);
            lock.notifyAll();
        }
        syncThread.interrupt();
    }
}
