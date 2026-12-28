package com.exchange.engine;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 엔진의 결정론을 검증한다. W4 의 WAL 재생 복구 전체가 이 성질 하나에 걸려 있다.
 * <p>
 * 엔진이 내부에서 시계나 난수를 한 번이라도 쓰는 순간 이 테스트가 깨진다.
 * 그래서 이 테스트는 "복구가 동작한다"를 엔진 구현 전에 미리 보장하는 장치이기도 하다.
 */
class EngineDeterminismTest {

    private static final int COMMAND_COUNT = 4_000;

    @Test
    @DisplayName("같은 명령 스트림은 언제나 같은 이벤트 스트림을 만든다")
    void sameCommandsProduceSameEvents() {
        List<Command> stream = new RandomCommandStream(20261228L).generate(COMMAND_COUNT);

        List<EngineEvent> first = runAll(stream);
        List<EngineEvent> second = runAll(stream);

        assertThat(second).isEqualTo(first);
    }

    @Test
    @DisplayName("재생이 끝난 엔진의 호가창은 원본과 완전히 같다")
    void replayReconstructsIdenticalBook() {
        List<Command> stream = new RandomCommandStream(1234L).generate(COMMAND_COUNT);

        MatchingEngine original = new MatchingEngine(Commands.KRW_BTC);
        stream.forEach(original::apply);

        // 장애 복구 시나리오: 새 프로세스가 WAL 을 처음부터 다시 흘려 넣는다
        MatchingEngine recovered = new MatchingEngine(Commands.KRW_BTC);
        stream.forEach(recovered::apply);

        assertThat(recovered.depth(Integer.MAX_VALUE)).isEqualTo(original.depth(Integer.MAX_VALUE));
        assertThat(recovered.restingOrderCount()).isEqualTo(original.restingOrderCount());
        assertThat(recovered.lastSequence()).isEqualTo(original.lastSequence());
    }

    @Test
    @DisplayName("체결 번호는 엔진 상태의 일부라 재생해도 같은 값이 나온다")
    void tradeIdsAreDeterministic() {
        List<Command> stream = new RandomCommandStream(777L).generate(1_000);

        List<Long> first = tradeIds(runAll(stream));
        List<Long> second = tradeIds(runAll(stream));

        assertThat(first).isNotEmpty().isEqualTo(second);
        // 체결 번호는 1부터 빈틈없이 증가한다
        assertThat(first).isEqualTo(java.util.stream.LongStream.rangeClosed(1, first.size())
                .boxed().toList());
    }

    @Test
    @DisplayName("시퀀스가 되돌아가면 조용히 처리하지 않고 즉시 멈춘다")
    void rejectsOutOfOrderSequence() {
        MatchingEngine engine = new MatchingEngine(Commands.KRW_BTC);
        Commands commands = new Commands();
        Command.PlaceOrder first = commands.limit("u", Side.BUY, 100_000_000, Commands.ONE_BTC);
        engine.apply(first);

        Command.PlaceOrder stale = new Command.PlaceOrder(first.sequence(), first.timestamp(),
                99L, "c-99", "u", Side.BUY, OrderType.LIMIT, TimeInForce.GTC,
                100_000_000, Commands.ONE_BTC);

        assertThatThrownBy(() -> engine.apply(stale))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("단조 증가");
    }

    private List<EngineEvent> runAll(List<Command> stream) {
        MatchingEngine engine = new MatchingEngine(Commands.KRW_BTC);
        List<EngineEvent> events = new ArrayList<>();
        for (Command command : stream) {
            events.addAll(engine.apply(command));
        }
        return events;
    }

    private List<Long> tradeIds(List<EngineEvent> events) {
        return events.stream()
                .filter(EngineEvent.TradeExecuted.class::isInstance)
                .map(event -> ((EngineEvent.TradeExecuted) event).tradeId())
                .toList();
    }
}
