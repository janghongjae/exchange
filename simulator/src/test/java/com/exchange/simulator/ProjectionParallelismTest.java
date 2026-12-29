package com.exchange.simulator;

import com.exchange.engine.Command;
import com.exchange.engine.EngineEvent;
import com.exchange.engine.MatchingEngine;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 투영을 여러 스레드로 나눌 수 있는지 따져 본다.
 * <p>
 * 나누려면 동시에 처리할 명령들이 <b>서로 다른 계정을 건드려야</b> 한다.
 * 같은 계정을 건드리면 잠금이 겹쳐 직렬화되고, 나눈 의미가 사라진다.
 * <p>
 * 이 테스트는 실제 주문 흐름에서 그 조건이 얼마나 성립하는지를 센다.
 * 결과는 ADR-0013 의 근거로 쓴다.
 */
class ProjectionParallelismTest {

    private static final int COMMANDS = 20_000;

    /** 투영기가 잠그는 계정 집합을 같은 규칙으로 흉내 낸다. */
    private static Set<String> accountsTouchedBy(List<EngineEvent> events) {
        Set<String> keys = new LinkedHashSet<>();
        for (EngineEvent event : events) {
            switch (event) {
                case EngineEvent.TradeExecuted trade -> {
                    addUser(keys, trade.takerUserId());
                    addUser(keys, trade.makerUserId());
                    // 모든 체결이 공유하는 두 계정
                    keys.add("FEE:BTC");
                    keys.add("FEE:KRW");
                }
                case EngineEvent.OrderCanceled canceled -> addUser(keys, canceled.userId());
                case EngineEvent.OrderRejected rejected -> addUser(keys, rejected.userId());
                case EngineEvent.OrderAccepted ignored -> {
                    // 원장을 움직이지 않는다
                }
            }
        }
        return keys;
    }

    private static void addUser(Set<String> keys, String userId) {
        keys.add(userId + ":BTC:AVAILABLE");
        keys.add(userId + ":BTC:LOCKED");
        keys.add(userId + ":KRW:AVAILABLE");
        keys.add(userId + ":KRW:LOCKED");
    }

    @Test
    @DisplayName("체결이 섞인 명령끼리는 계정이 반드시 겹친다")
    void tradingCommandsAlwaysCollide() {
        MatchingEngine engine = new MatchingEngine(BenchmarkSupport.KRW_BTC.engine());
        List<Set<String>> touched = new ArrayList<>();
        int withLedgerEffect = 0;
        int withTrade = 0;

        for (Command command : new OrderFlowGenerator(9L).generate(COMMANDS)) {
            List<EngineEvent> events = engine.apply(command);
            engine.drainBookChanges();

            Set<String> keys = accountsTouchedBy(events);
            if (!keys.isEmpty()) {
                withLedgerEffect++;
                touched.add(keys);
            }
            if (events.stream().anyMatch(EngineEvent.TradeExecuted.class::isInstance)) {
                withTrade++;
            }
        }

        // 원장을 움직이는 명령끼리, 이웃한 쌍이 독립인 비율
        int independentPairs = 0;
        for (int i = 1; i < touched.size(); i++) {
            if (Collections.disjoint(touched.get(i - 1), touched.get(i))) {
                independentPairs++;
            }
        }
        double independentRatio = independentPairs * 100.0 / (touched.size() - 1);
        double tradeRatio = withTrade * 100.0 / withLedgerEffect;

        // 독립적인 쪽만 병렬로 돌 수 있다. 나머지는 잠금이 겹쳐 직렬화된다.
        // 암달의 법칙: 스레드를 아무리 늘려도 1/(1 - 병렬가능비율) 을 넘지 못한다.
        double parallelUpperBound = 1.0 / (1.0 - independentRatio / 100.0);

        System.out.printf("""

                --- 투영 병렬화 여지 ---
                  원장을 움직이는 명령      %,d건
                  그중 체결을 포함          %,d건 (%.1f%%)   ← 서로 수수료 계정을 공유한다
                  이웃한 쌍이 독립인 비율   %.1f%%
                  병렬화 이론적 상한        %.2f배 (스레드를 무한히 늘려도)
                %n""", withLedgerEffect, withTrade, tradeRatio, independentRatio, parallelUpperBound);

        assertThat(withTrade).as("체결이 없으면 분석이 의미 없다").isGreaterThan(1_000);
        assertThat(tradeRatio)
                .as("체결이 과반이면 직렬 구간이 지배적이다")
                .isGreaterThan(50.0);
        assertThat(parallelUpperBound)
                .as("병렬화로 얻을 수 있는 최대치. 이 값이 작으면 다른 길을 찾아야 한다")
                .isLessThan(2.0);
    }
}
