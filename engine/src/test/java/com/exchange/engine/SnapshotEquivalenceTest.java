package com.exchange.engine;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 스냅샷은 재생의 시작점을 앞으로 당기는 장치일 뿐, 결과를 바꾸면 안 된다.
 * <p>
 * "스냅샷에서 복원한 뒤 나머지를 재생한 엔진"과 "처음부터 전부 재생한 엔진"이
 * 구별되지 않아야 W4 의 복구가 성립한다.
 */
class SnapshotEquivalenceTest {

    private static final int TOTAL = 3_000;
    private static final int SNAPSHOT_AT = 1_500;

    @Test
    @DisplayName("스냅샷에서 복원한 엔진은 처음부터 재생한 엔진과 구별되지 않는다")
    void restoredEngineIsIndistinguishableFromFullReplay() {
        List<Command> stream = new RandomCommandStream(4242L).generate(TOTAL);
        List<Command> head = stream.subList(0, SNAPSHOT_AT);
        List<Command> tail = stream.subList(SNAPSHOT_AT, TOTAL);

        // 전부 재생한 엔진
        MatchingEngine full = new MatchingEngine(Commands.KRW_BTC);
        head.forEach(full::apply);
        List<EngineEvent> fullTailEvents = applyAll(full, tail);

        // 앞부분만 재생하고 스냅샷을 뜬 뒤, 복원해서 나머지를 재생한 엔진
        MatchingEngine beforeCrash = new MatchingEngine(Commands.KRW_BTC);
        head.forEach(beforeCrash::apply);
        EngineSnapshot snapshot = beforeCrash.snapshot();

        MatchingEngine restored = MatchingEngine.restoredFrom(Commands.KRW_BTC, snapshot);
        List<EngineEvent> restoredTailEvents = applyAll(restored, tail);

        assertThat(restoredTailEvents)
                .as("복원 후 발생한 이벤트가 전부 재생한 경우와 달라졌다")
                .isEqualTo(fullTailEvents);
        assertThat(restored.snapshot()).isEqualTo(full.snapshot());
        assertThat(restored.depth(Integer.MAX_VALUE)).isEqualTo(full.depth(Integer.MAX_VALUE));
    }

    @Test
    @DisplayName("스냅샷은 호가창에 남은 주문을 체결 우선순위 순서로 담는다")
    void snapshotPreservesMatchingOrder() {
        MatchingEngine engine = new MatchingEngine(Commands.KRW_BTC);
        Commands commands = new Commands();

        engine.apply(commands.limit("second", Side.SELL, 101_000_000, Commands.ONE_BTC));
        engine.apply(commands.limit("first", Side.SELL, 100_000_000, Commands.ONE_BTC));
        engine.apply(commands.limit("third", Side.SELL, 101_000_000, Commands.ONE_BTC));
        engine.apply(commands.limit("bidder", Side.BUY, 99_000_000, Commands.ONE_BTC));

        List<EngineSnapshot.RestingOrderState> orders = engine.snapshot().orders();

        assertThat(orders).extracting(EngineSnapshot.RestingOrderState::userId)
                .as("매수가 먼저, 매도는 낮은 가격부터, 같은 가격은 먼저 들어온 순서")
                .containsExactly("bidder", "first", "second", "third");
    }

    @Test
    @DisplayName("부분 체결된 주문은 잔량까지 복원된다")
    void snapshotCarriesPartialFillState() {
        MatchingEngine engine = new MatchingEngine(Commands.KRW_BTC);
        Commands commands = new Commands();

        engine.apply(commands.limit("maker", Side.SELL, 100_000_000, Commands.ONE_BTC));
        engine.apply(commands.limit("taker", Side.BUY, 100_000_000, Commands.ONE_BTC / 4));

        EngineSnapshot snapshot = engine.snapshot();
        assertThat(snapshot.orders()).singleElement().satisfies(order -> {
            assertThat(order.quantity()).isEqualTo(Commands.ONE_BTC);
            assertThat(order.remaining()).isEqualTo(Commands.ONE_BTC * 3 / 4);
        });

        MatchingEngine restored = MatchingEngine.restoredFrom(Commands.KRW_BTC, snapshot);
        assertThat(restored.depth(5).asks().getFirst().quantity())
                .isEqualTo(Commands.ONE_BTC * 3 / 4);
    }

    @Test
    @DisplayName("다른 심볼의 스냅샷으로는 복원하지 않는다")
    void refusesSnapshotFromAnotherSymbol() {
        MatchingEngine engine = new MatchingEngine(Commands.KRW_BTC);
        EngineSnapshot snapshot = engine.snapshot();
        Symbol other = Symbol.of("KRW-ETH", "ETH", "KRW", 0, 8);

        assertThatThrownBy(() -> MatchingEngine.restoredFrom(other, snapshot))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("다른 심볼");
    }

    private List<EngineEvent> applyAll(MatchingEngine engine, List<Command> commands) {
        List<EngineEvent> events = new ArrayList<>();
        commands.forEach(command -> events.addAll(engine.apply(command)));
        return events;
    }
}
