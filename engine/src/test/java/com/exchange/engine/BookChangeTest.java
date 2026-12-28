package com.exchange.engine;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 실시간 피드의 근본 조건: <b>델타만 따라가도 호가창이 정확히 재현되어야 한다.</b>
 * <p>
 * 하나라도 빠지거나 틀리면 구독자의 호가창이 조용히 어긋나고, 그 상태로 계속 간다.
 * 그래서 무작위 명령 스트림을 흘리며 매 명령마다 "델타로 만든 호가창"과
 * "엔진의 진짜 호가창"을 통째로 비교한다.
 */
class BookChangeTest {

    private static final int COMMAND_COUNT = 6_000;

    /** 델타만 받아 호가창을 따라 그리는, 구독자 입장의 거울. */
    private static final class MirrorBook {
        final Map<Long, Long> bids = new TreeMap<>(Comparator.reverseOrder());
        final Map<Long, Long> asks = new TreeMap<>();

        void apply(BookChange change) {
            Map<Long, Long> side = change.side() == Side.BUY ? bids : asks;
            if (change.isRemoval()) {
                side.remove(change.price());
            } else {
                side.put(change.price(), change.quantity());
            }
        }
    }

    @Test
    @DisplayName("델타만 따라가도 호가창이 엔진과 완전히 같아진다")
    void deltasFullyReconstructTheBook() {
        MatchingEngine engine = new MatchingEngine(Commands.KRW_BTC);
        MirrorBook mirror = new MirrorBook();
        int totalChanges = 0;

        for (Command command : new RandomCommandStream(5150L).generate(COMMAND_COUNT)) {
            engine.apply(command);
            List<BookChange> changes = engine.drainBookChanges();
            changes.forEach(mirror::apply);
            totalChanges += changes.size();

            assertThatMirrorMatches(mirror, engine, command.sequence());
        }

        assertThat(totalChanges).as("델타가 전혀 없으면 검증이 공허하다").isGreaterThan(1_000);
        assertThat(mirror.bids).as("호가창이 비어 있으면 검증이 공허하다").isNotEmpty();
    }

    @Test
    @DisplayName("같은 명령 스트림은 같은 델타 스트림을 만든다")
    void deltaStreamIsDeterministic() {
        List<Command> stream = new RandomCommandStream(616L).generate(2_000);

        assertThat(drainAll(stream)).isEqualTo(drainAll(stream));
    }

    @Test
    @DisplayName("체결로 잔량만 줄어든 가격대도 델타로 나간다")
    void partialFillEmitsDelta() {
        MatchingEngine engine = new MatchingEngine(Commands.KRW_BTC);
        Commands commands = new Commands();

        engine.apply(commands.limit("maker", Side.SELL, 100_000_000, Commands.ONE_BTC));
        engine.drainBookChanges();

        engine.apply(commands.limit("taker", Side.BUY, 100_000_000, Commands.ONE_BTC / 4));

        assertThat(engine.drainBookChanges()).singleElement().satisfies(change -> {
            assertThat(change.side()).isEqualTo(Side.SELL);
            assertThat(change.price()).isEqualTo(100_000_000L);
            assertThat(change.quantity()).isEqualTo(Commands.ONE_BTC * 3 / 4);
            assertThat(change.isRemoval()).isFalse();
        });
    }

    @Test
    @DisplayName("가격대가 비면 삭제 델타가 나간다")
    void emptiedLevelEmitsRemoval() {
        MatchingEngine engine = new MatchingEngine(Commands.KRW_BTC);
        Commands commands = new Commands();

        engine.apply(commands.limit("maker", Side.SELL, 100_000_000, Commands.ONE_BTC));
        engine.drainBookChanges();

        engine.apply(commands.limit("taker", Side.BUY, 100_000_000, Commands.ONE_BTC));

        assertThat(engine.drainBookChanges()).singleElement().satisfies(change -> {
            assertThat(change.isRemoval()).isTrue();
            assertThat(change.price()).isEqualTo(100_000_000L);
        });
    }

    @Test
    @DisplayName("호가창을 건드리지 않은 명령은 델타를 만들지 않는다")
    void untouchedBookEmitsNothing() {
        MatchingEngine engine = new MatchingEngine(Commands.KRW_BTC);
        Commands commands = new Commands();

        // 존재하지 않는 주문 취소 — 거절되고 호가창은 그대로다
        engine.apply(commands.cancel("nobody", 12345L));

        assertThat(engine.drainBookChanges()).isEmpty();
    }

    private void assertThatMirrorMatches(MirrorBook mirror, MatchingEngine engine, long sequence) {
        BookDepth depth = engine.depth(Integer.MAX_VALUE);

        assertThat(mirror.bids.entrySet().stream().map(e -> e.getKey() + ":" + e.getValue()).toList())
                .as("시퀀스 %d 에서 매수 호가가 어긋났다", sequence)
                .isEqualTo(depth.bids().stream()
                        .map(level -> level.price() + ":" + level.quantity()).toList());

        assertThat(mirror.asks.entrySet().stream().map(e -> e.getKey() + ":" + e.getValue()).toList())
                .as("시퀀스 %d 에서 매도 호가가 어긋났다", sequence)
                .isEqualTo(depth.asks().stream()
                        .map(level -> level.price() + ":" + level.quantity()).toList());
    }

    private List<BookChange> drainAll(List<Command> stream) {
        MatchingEngine engine = new MatchingEngine(Commands.KRW_BTC);
        List<BookChange> all = new java.util.ArrayList<>();
        for (Command command : stream) {
            engine.apply(command);
            all.addAll(engine.drainBookChanges());
        }
        return all;
    }
}
