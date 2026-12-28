package com.exchange.engine;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 무작위 명령 스트림을 흘려 넣고, 엔진이 선언한 불변식이 단 한 번도 깨지지 않는지 확인한다.
 * <p>
 * 손으로 쓴 단위 테스트는 떠올린 상황만 검증한다. 이 테스트는 떠올리지 못한 조합을 훑는다.
 * 시드를 고정했으므로 실패하면 언제든 같은 입력으로 재현된다.
 */
class EngineInvariantTest {

    private static final int COMMAND_COUNT = 8_000;

    /** 주문 하나의 수량 회계. */
    private static final class OrderState {
        final long quantity;
        final long price;
        final Side side;
        final OrderType type;
        final TimeInForce timeInForce;
        long filled;
        long canceled;
        boolean closed;

        OrderState(EngineEvent.OrderAccepted accepted) {
            this.quantity = accepted.quantity();
            this.price = accepted.price();
            this.side = accepted.side();
            this.type = accepted.type();
            this.timeInForce = accepted.timeInForce();
        }

        long remaining() {
            return quantity - filled - canceled;
        }
    }

    @Test
    @DisplayName("무작위 8000개 명령을 흘려도 불변식이 한 번도 깨지지 않는다")
    void invariantsHoldAcrossRandomCommandStream() {
        MatchingEngine engine = new MatchingEngine(Commands.KRW_BTC);
        List<Command> stream = new RandomCommandStream(20261228L).generate(COMMAND_COUNT);

        Map<Long, OrderState> orders = new HashMap<>();
        List<EngineEvent.TradeExecuted> allTrades = new ArrayList<>();
        long previousSequence = 0;

        for (Command command : stream) {
            List<EngineEvent> events = engine.apply(command);

            for (EngineEvent event : events) {
                assertThat(event.sequence())
                        .as("이벤트는 자신을 유발한 명령의 시퀀스를 그대로 달고 나온다")
                        .isEqualTo(command.sequence());

                switch (event) {
                    case EngineEvent.OrderAccepted accepted ->
                            orders.put(accepted.orderId(), new OrderState(accepted));
                    case EngineEvent.TradeExecuted trade -> {
                        recordTrade(orders, trade);
                        allTrades.add(trade);
                    }
                    case EngineEvent.OrderCanceled canceled -> {
                        OrderState state = orders.get(canceled.orderId());
                        assertThat(state).as("취소된 주문은 접수된 적이 있어야 한다").isNotNull();
                        state.canceled += canceled.remainingQuantity();
                        state.closed = true;
                    }
                    case EngineEvent.OrderRejected ignored -> {
                    }
                }
            }

            assertBookNotCrossed(engine);
            previousSequence = command.sequence();
        }

        assertThat(previousSequence).isEqualTo(engine.lastSequence());
        assertThat(allTrades).as("무작위 스트림이 체결을 전혀 만들지 못하면 테스트가 무의미하다").isNotEmpty();

        assertQuantityConservation(orders);
        assertImmediateOrdersNeverRest(orders);
        assertTradePricesRespectLimits(orders, allTrades);
        assertBookMatchesAccounting(engine, orders);
        assertStreamActuallyExercisedTheEngine(engine, orders, allTrades);
    }

    /**
     * 불변식 테스트가 공허해지지 않도록, 스트림이 실제로 엔진을 굴렸는지 확인한다.
     * 전부 거절당해 아무 일도 일어나지 않았다면 위의 모든 단언은 자동으로 통과한다.
     * (현재 시드 기준: 접수 7048, 체결 5648, 취소 535, 잔존 540)
     */
    private void assertStreamActuallyExercisedTheEngine(MatchingEngine engine,
                                                        Map<Long, OrderState> orders,
                                                        List<EngineEvent.TradeExecuted> trades) {
        assertThat(trades).as("체결이 거의 없으면 매칭 경로가 검증되지 않는다").hasSizeGreaterThan(1_000);
        assertThat(engine.restingOrderCount()).as("호가창에 남은 주문이 있어야 잔량 경로가 검증된다")
                .isGreaterThan(100);
        assertThat(orders.values()).as("취소 경로도 지나가야 한다")
                .anySatisfy(state -> assertThat(state.closed).isTrue());
        assertThat(orders.values()).as("부분 체결 경로도 지나가야 한다")
                .anySatisfy(state -> {
                    assertThat(state.filled).isPositive();
                    assertThat(state.filled).isLessThan(state.quantity);
                });
    }

    private void recordTrade(Map<Long, OrderState> orders, EngineEvent.TradeExecuted trade) {
        assertThat(trade.quantity()).as("체결 수량은 양수다").isPositive();
        assertThat(trade.notional())
                .as("체결대금은 가격·수량에서 결정론적으로 계산된다")
                .isEqualTo(Notional.notional(trade.price(), trade.quantity(),
                        Commands.KRW_BTC.quantityScale()));
        assertThat(trade.takerOrderId())
                .as("자기 주문끼리 체결될 수 없다")
                .isNotEqualTo(trade.makerOrderId());

        OrderState taker = orders.get(trade.takerOrderId());
        OrderState maker = orders.get(trade.makerOrderId());
        assertThat(taker).isNotNull();
        assertThat(maker).isNotNull();

        taker.filled += trade.quantity();
        maker.filled += trade.quantity();

        assertThat(taker.filled).as("체결 누계가 주문 수량을 넘을 수 없다").isLessThanOrEqualTo(taker.quantity);
        assertThat(maker.filled).as("체결 누계가 주문 수량을 넘을 수 없다").isLessThanOrEqualTo(maker.quantity);
        assertThat(trade.makerFullyFilled()).isEqualTo(maker.filled == maker.quantity);
    }

    /** I1: 매수 최우선 호가는 언제나 매도 최우선 호가보다 낮다. 교차한 채로 남는 호가창은 버그다. */
    private void assertBookNotCrossed(MatchingEngine engine) {
        BookDepth depth = engine.depth(Integer.MAX_VALUE);
        Long bestBid = depth.bestBid();
        Long bestAsk = depth.bestAsk();
        if (bestBid != null && bestAsk != null) {
            assertThat(bestBid).as("호가창이 교차한 채로 남았다").isLessThan(bestAsk);
        }
        assertSorted(depth.bids(), true);
        assertSorted(depth.asks(), false);
    }

    private void assertSorted(List<BookDepth.Level> levels, boolean descending) {
        for (int i = 1; i < levels.size(); i++) {
            long previous = levels.get(i - 1).price();
            long current = levels.get(i).price();
            assertThat(descending ? previous > current : previous < current)
                    .as("호가가 정렬되어 있지 않다: %d, %d", previous, current)
                    .isTrue();
        }
        assertThat(levels).allSatisfy(level -> {
            assertThat(level.quantity()).as("빈 가격대가 호가창에 남아 있다").isPositive();
            assertThat(level.orderCount()).isPositive();
        });
    }

    /** I2: 모든 주문에 대해 체결 + 취소 + 잔여 = 최초 수량. 수량은 생기지도 사라지지도 않는다. */
    private void assertQuantityConservation(Map<Long, OrderState> orders) {
        orders.forEach((orderId, state) -> {
            assertThat(state.filled + state.canceled)
                    .as("주문 #%d 의 체결+취소가 주문 수량을 넘었다", orderId)
                    .isLessThanOrEqualTo(state.quantity);
            if (state.closed) {
                assertThat(state.remaining())
                        .as("종료된 주문 #%d 에 잔량이 남아 있다", orderId)
                        .isZero();
            }
        });
    }

    /** I3: 즉시 체결 조건 주문은 절대 호가창에 남지 않는다. */
    private void assertImmediateOrdersNeverRest(Map<Long, OrderState> orders) {
        orders.values().stream()
                .filter(state -> state.type == OrderType.MARKET
                        || state.timeInForce != TimeInForce.GTC)
                .forEach(state -> assertThat(state.remaining())
                        .as("%s %s 주문이 호가창에 남았다", state.type, state.timeInForce)
                        .isZero());
    }

    /** I4: 체결가는 taker 의 지정가를 위반하지 않는다. 시장가는 가격 제한이 없다. */
    private void assertTradePricesRespectLimits(Map<Long, OrderState> orders,
                                                List<EngineEvent.TradeExecuted> trades) {
        for (EngineEvent.TradeExecuted trade : trades) {
            OrderState taker = orders.get(trade.takerOrderId());
            if (taker.type == OrderType.MARKET) {
                continue;
            }
            if (taker.side == Side.BUY) {
                assertThat(trade.price())
                        .as("매수 지정가보다 비싸게 체결되었다")
                        .isLessThanOrEqualTo(taker.price);
            } else {
                assertThat(trade.price())
                        .as("매도 지정가보다 싸게 체결되었다")
                        .isGreaterThanOrEqualTo(taker.price);
            }
        }
    }

    /** I5: 호가창의 실제 잔량 총합 = 회계상 남아 있어야 할 수량 총합. */
    private void assertBookMatchesAccounting(MatchingEngine engine, Map<Long, OrderState> orders) {
        long expectedResting = orders.values().stream()
                .filter(state -> !state.closed)
                .mapToLong(OrderState::remaining)
                .sum();

        BookDepth depth = engine.depth(Integer.MAX_VALUE);
        long actualResting = depth.bids().stream().mapToLong(BookDepth.Level::quantity).sum()
                + depth.asks().stream().mapToLong(BookDepth.Level::quantity).sum();

        assertThat(actualResting)
                .as("호가창 잔량 총합이 회계와 다르다 — 수량이 새고 있다")
                .isEqualTo(expectedResting);

        long expectedOrderCount = orders.values().stream()
                .filter(state -> !state.closed && state.remaining() > 0)
                .count();
        assertThat(engine.restingOrderCount()).isEqualTo(expectedOrderCount);
    }
}
