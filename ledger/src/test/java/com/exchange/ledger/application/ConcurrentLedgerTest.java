package com.exchange.ledger.application;

import com.exchange.ledger.adapter.PostgresLedgerTest;
import com.exchange.ledger.domain.AccountKey;
import com.exchange.ledger.domain.Assets;
import com.exchange.ledger.domain.EntryRef;
import com.exchange.ledger.domain.EventType;
import com.exchange.ledger.domain.InsufficientFundsException;
import com.exchange.ledger.domain.JournalEntry;
import com.exchange.ledger.domain.Money;
import com.exchange.ledger.domain.OwnerType;
import com.exchange.ledger.port.BalanceSnapshot;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 이 프로젝트에서 가장 중요한 테스트.
 * <p>
 * 수많은 스레드가 같은 계정들을 동시에 때려도 <b>돈의 총량은 변하지 않는다</b>는 것을 확인한다.
 * 개별 이체의 성공·실패는 중요하지 않다. 다음 세 가지가 깨지지 않아야 한다.
 * <ol>
 *   <li>사용자 잔고 총합 = 최초 입금 총액</li>
 *   <li>어떤 사용자 계정도 음수가 되지 않는다</li>
 *   <li>잔고 캐시가 원장 도출값과 일치한다</li>
 * </ol>
 * 교착(deadlock)이 나지 않는 것은 운이 아니라 설계다.
 * 어댑터가 잔고 행을 항상 account_id 오름차순으로 잠그므로 순환 대기가 생길 수 없다.
 */
class ConcurrentLedgerTest extends PostgresLedgerTest {

    private static final Instant NOW = Instant.parse("2026-01-02T03:04:05Z");

    private static final int USERS = 8;
    private static final int THREADS = 16;
    private static final int TRANSFERS_PER_THREAD = 60;
    private static final long INITIAL_BALANCE = 1_000_000L;

    @Test
    @Timeout(value = 120, unit = TimeUnit.SECONDS)
    @DisplayName("동시 이체가 폭주해도 총액이 보존되고 음수 잔고가 생기지 않는다")
    void concurrentTransfersPreserveTotalAndNeverGoNegative() throws Exception {
        for (int i = 0; i < USERS; i++) {
            ledger.deposit(user(i), Money.of(Assets.KRW, INITIAL_BALANCE),
                    EntryRef.of("DEPOSIT", "seed-" + i), NOW);
        }
        BigDecimal expectedTotal = BigDecimal.valueOf(INITIAL_BALANCE * USERS);
        assertThat(totalUserBalance()).isEqualByComparingTo(expectedTotal);

        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger sequence = new AtomicInteger();
        AtomicInteger applied = new AtomicInteger();
        AtomicInteger rejected = new AtomicInteger();

        List<Callable<Void>> tasks = new ArrayList<>();
        for (int t = 0; t < THREADS; t++) {
            tasks.add(() -> {
                start.await();
                for (int i = 0; i < TRANSFERS_PER_THREAD; i++) {
                    int from = ThreadLocalRandom.current().nextInt(USERS);
                    int to = ThreadLocalRandom.current().nextInt(USERS);
                    if (from == to) {
                        continue;
                    }
                    long amount = ThreadLocalRandom.current().nextLong(1, 200_000);
                    try {
                        transfer(user(from), user(to), amount, sequence.incrementAndGet());
                        applied.incrementAndGet();
                    } catch (InsufficientFundsException expected) {
                        // 잔고 부족 거부는 정상 동작이다. 총액 보존과는 무관하다.
                        rejected.incrementAndGet();
                    }
                }
                return null;
            });
        }

        try (ExecutorService pool = Executors.newFixedThreadPool(THREADS)) {
            List<Future<Void>> futures = pool.invokeAll(tasksStartedBy(start, tasks));
            for (Future<Void> future : futures) {
                future.get(); // 예상 못 한 예외는 여기서 터진다
            }
        }

        assertThat(applied.get())
                .as("이체가 실제로 일어나야 테스트가 의미를 가진다")
                .isGreaterThan(0);

        assertThat(totalUserBalance())
                .as("동시 이체 %d건 적용·%d건 거부 후에도 총액은 보존되어야 한다", applied.get(), rejected.get())
                .isEqualByComparingTo(expectedTotal);

        assertThat(repository.balances())
                .filteredOn(snapshot -> snapshot.account().ownerType() == OwnerType.USER)
                .allSatisfy(snapshot -> assertThat(snapshot.balance().isNegative()).isFalse());

        assertThat(repository.derivedAssetTotals().values()).allMatch(Money::isZero);

        var report = reconciliation.verify();
        assertThat(report.isClean()).as(report.describe()).isTrue();
    }

    /** 모든 스레드가 풀에 올라간 뒤 동시에 출발하도록 래핑한다. */
    private List<Callable<Void>> tasksStartedBy(CountDownLatch start, List<Callable<Void>> tasks) {
        List<Callable<Void>> wrapped = new ArrayList<>(tasks.size());
        for (Callable<Void> task : tasks) {
            wrapped.add(() -> {
                start.countDown();
                return task.call();
            });
        }
        return wrapped;
    }

    private void transfer(String from, String to, long amount, int seq) {
        ledger.post(JournalEntry.builder(EventType.ADJUSTMENT, EntryRef.of("TRANSFER", "tx-" + seq), NOW)
                .transfer(AccountKey.userAvailable(from, Assets.KRW),
                        AccountKey.userAvailable(to, Assets.KRW),
                        Money.of(Assets.KRW, amount))
                .build());
    }

    private static String user(int index) {
        return "u" + index;
    }

    /** 사용자 계정 잔고의 총합. 게이트웨이 같은 시스템 계정은 제외한다. */
    private BigDecimal totalUserBalance() {
        BigDecimal total = BigDecimal.ZERO;
        for (BalanceSnapshot snapshot : repository.balances()) {
            if (snapshot.account().ownerType() == OwnerType.USER) {
                total = total.add(snapshot.balance().amount());
            }
        }
        return total;
    }
}
