package com.exchange.trading;

import com.exchange.ledger.domain.Assets;
import com.exchange.trading.application.OrderResult;
import com.exchange.trading.domain.OrderStatus;
import com.exchange.wal.SyncPolicy;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 그룹 커밋에서도 복구 보장이 그대로인지 확인한다.
 * <p>
 * {@link CrashRecoveryTest} 의 시나리오를 전부 물려받아 같은 검증을 다시 돌린다.
 * 기록 방식을 바꿨다고 약속이 바뀌어서는 안 된다 —
 * <b>응답을 받은 주문은 재시작 뒤에도 살아 있어야 한다.</b>
 * <p>
 * 아래에는 그룹 커밋에서만 의미가 있는 시나리오를 더한다.
 */
class GroupCommitRecoveryTest extends CrashRecoveryTest {

    @Override
    protected SyncPolicy syncPolicy() {
        return SyncPolicy.GROUP;
    }

    /**
     * 그룹 커밋이 깨뜨리기 가장 쉬운 보장.
     * <p>
     * {@code fsync} 를 미루면 "원장은 움직였는데 WAL 에는 없는" 명령이 생길 수 있다.
     * 그 상태로 재시작하면 엔진은 그 체결을 모르고 DB 는 안다 — 둘이 다른 이야기를 하게 된다.
     * 그래서 원장 반영 전에 디스크 기록을 기다린다.
     * <p>
     * 여러 스레드로 주문을 몰아넣어 묶음이 실제로 만들어지게 한 뒤, 급사시키고 복구해서
     * 엔진과 주문 저장소가 한 건도 어긋나지 않는지 본다.
     */
    @Test
    @Timeout(value = 180, unit = TimeUnit.SECONDS)
    @DisplayName("묶음이 만들어지는 중에 급사해도 엔진과 주문 저장소가 일치한다")
    void batchedWritesStayConsistentAcrossCrash() throws Exception {
        List<String> users = List.of("alice", "bob", "carol", "dave");
        for (String user : users) {
            deposit(user, krw(2_000_000_000L));
            deposit(user, btc("20"));
        }

        List<Callable<Void>> tasks = new ArrayList<>();
        for (int t = 0; t < 8; t++) {
            int index = t;
            tasks.add(() -> {
                for (int i = 0; i < 40; i++) {
                    String user = users.get((index + i) % users.size());
                    long price = 100_000_000L + ((i % 7) - 3) * 100_000L;
                    if ((index + i) % 2 == 0) {
                        buy(user, price, ONE_BTC / 20);
                    } else {
                        sell(user, price, ONE_BTC / 20);
                    }
                }
                return null;
            });
        }

        try (ExecutorService pool = Executors.newFixedThreadPool(8)) {
            for (Future<Void> future : pool.invokeAll(tasks)) {
                future.get();
            }
        }

        long sequenceBefore = engines.require(KRW_BTC.id()).lastSequence();
        assertThat(sequenceBefore).as("주문이 충분히 들어가야 묶임이 생긴다").isGreaterThan(100);

        restart();

        assertThat(engines.require(KRW_BTC.id()).lastSequence())
                .as("응답을 받은 주문이 재생에서 빠지면 약속을 깬 것이다")
                .isEqualTo(sequenceBefore);
        assertEngineMatchesOrderStore();
        assertLedgerIsClean();
    }

    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    @DisplayName("응답을 받은 주문은 재시작 후에도 호가창에 그대로 있다")
    void acknowledgedOrdersSurviveRestart() {
        deposit("alice", krw(1_000_000_000L));

        List<Long> orderIds = new ArrayList<>();
        for (int i = 0; i < 25; i++) {
            OrderResult result = buy("alice", 99_000_000L - i * 100_000L, ONE_BTC / 10);
            assertThat(result.order().status()).isEqualTo(OrderStatus.OPEN);
            orderIds.add(result.order().id());
        }

        restart();

        assertThat(engines.require(KRW_BTC.id()).restingOrderCount()).isEqualTo(orderIds.size());
        for (long orderId : orderIds) {
            assertThat(reload(orderId).status())
                    .as("주문 %d 가 응답 후 사라졌다", orderId)
                    .isEqualTo(OrderStatus.OPEN);
        }
        assertThat(locked("alice", Assets.KRW).isPositive()).isTrue();
        assertEngineMatchesOrderStore();
        assertLedgerIsClean();
    }
}
