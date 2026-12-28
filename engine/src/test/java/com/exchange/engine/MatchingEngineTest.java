package com.exchange.engine;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.exchange.engine.Commands.ONE_BTC;
import static org.assertj.core.api.Assertions.assertThat;

class MatchingEngineTest {

    private MatchingEngine engine;
    private Commands commands;

    @BeforeEach
    void setUp() {
        engine = new MatchingEngine(Commands.KRW_BTC);
        commands = new Commands();
    }

    private List<EngineEvent> apply(Command command) {
        return engine.apply(command);
    }

    private List<EngineEvent.TradeExecuted> trades(List<EngineEvent> events) {
        return events.stream()
                .filter(EngineEvent.TradeExecuted.class::isInstance)
                .map(EngineEvent.TradeExecuted.class::cast)
                .toList();
    }

    @Nested
    @DisplayName("지정가 주문")
    class LimitOrders {

        @Test
        @DisplayName("교차하지 않는 주문은 호가창에 쌓인다")
        void restsWhenNotCrossing() {
            apply(commands.limit("maker", Side.BUY, 99_000_000, ONE_BTC));
            apply(commands.limit("maker", Side.SELL, 101_000_000, ONE_BTC));

            BookDepth depth = engine.depth(5);
            assertThat(depth.bestBid()).isEqualTo(99_000_000L);
            assertThat(depth.bestAsk()).isEqualTo(101_000_000L);
            assertThat(engine.restingOrderCount()).isEqualTo(2);
        }

        @Test
        @DisplayName("체결가는 호가창에 먼저 있던 쪽(maker)의 가격이다")
        void tradesAtMakerPrice() {
            apply(commands.limit("maker", Side.SELL, 100_000_000, ONE_BTC));
            // 더 비싸게 사겠다고 들어와도 maker 가격에 체결된다
            List<EngineEvent> events = apply(commands.limit("taker", Side.BUY, 105_000_000, ONE_BTC));

            assertThat(trades(events)).singleElement().satisfies(trade -> {
                assertThat(trade.price()).isEqualTo(100_000_000L);
                assertThat(trade.quantity()).isEqualTo(ONE_BTC);
                assertThat(trade.notional()).isEqualTo(100_000_000L);
                assertThat(trade.takerSide()).isEqualTo(Side.BUY);
                assertThat(trade.makerFullyFilled()).isTrue();
            });
            assertThat(engine.restingOrderCount()).isZero();
        }

        @Test
        @DisplayName("부분 체결되면 잔량이 호가창에 남는다")
        void partialFillLeavesRemainder() {
            apply(commands.limit("maker", Side.SELL, 100_000_000, ONE_BTC / 2));
            List<EngineEvent> events = apply(commands.limit("taker", Side.BUY, 100_000_000, ONE_BTC));

            assertThat(trades(events)).singleElement()
                    .extracting(EngineEvent.TradeExecuted::quantity)
                    .isEqualTo(ONE_BTC / 2);
            // taker 잔량 0.5 BTC 가 매수 호가로 남는다
            assertThat(engine.depth(5).bestBid()).isEqualTo(100_000_000L);
            assertThat(engine.depth(5).bids().getFirst().quantity()).isEqualTo(ONE_BTC / 2);
        }

        @Test
        @DisplayName("여러 가격대를 걸쳐 체결하면 유리한 가격부터 소진한다")
        void sweepsBestPricesFirst() {
            apply(commands.limit("m1", Side.SELL, 100_000_000, ONE_BTC));
            apply(commands.limit("m2", Side.SELL, 101_000_000, ONE_BTC));
            apply(commands.limit("m3", Side.SELL, 102_000_000, ONE_BTC));

            List<EngineEvent> events = apply(
                    commands.limit("taker", Side.BUY, 101_000_000, ONE_BTC * 3));

            assertThat(trades(events))
                    .extracting(EngineEvent.TradeExecuted::price)
                    .containsExactly(100_000_000L, 101_000_000L);
            // 102,000,000 은 지정가를 넘으므로 체결되지 않고, 남은 1 BTC 는 매수 호가가 된다
            assertThat(engine.depth(5).bestAsk()).isEqualTo(102_000_000L);
            assertThat(engine.depth(5).bestBid()).isEqualTo(101_000_000L);
        }
    }

    @Nested
    @DisplayName("가격-시간 우선순위")
    class PriceTimePriority {

        @Test
        @DisplayName("같은 가격에서는 먼저 들어온 주문이 먼저 체결된다")
        void fifoWithinPriceLevel() {
            apply(commands.limit("first", Side.SELL, 100_000_000, ONE_BTC));
            apply(commands.limit("second", Side.SELL, 100_000_000, ONE_BTC));
            apply(commands.limit("third", Side.SELL, 100_000_000, ONE_BTC));

            List<EngineEvent> events = apply(
                    commands.limit("taker", Side.BUY, 100_000_000, ONE_BTC * 3));

            assertThat(trades(events))
                    .extracting(EngineEvent.TradeExecuted::makerUserId)
                    .containsExactly("first", "second", "third");
        }

        @Test
        @DisplayName("부분 체결된 주문은 큐 앞자리를 유지한다")
        void partiallyFilledOrderKeepsItsPlace() {
            apply(commands.limit("first", Side.SELL, 100_000_000, ONE_BTC));
            apply(commands.limit("second", Side.SELL, 100_000_000, ONE_BTC));

            apply(commands.limit("t1", Side.BUY, 100_000_000, ONE_BTC / 2));
            List<EngineEvent> events = apply(commands.limit("t2", Side.BUY, 100_000_000, ONE_BTC));

            // first 의 남은 0.5 BTC 가 second 보다 먼저 체결되어야 한다
            assertThat(trades(events))
                    .extracting(EngineEvent.TradeExecuted::makerUserId)
                    .containsExactly("first", "second");
        }

        @Test
        @DisplayName("더 유리한 가격이 먼저다 — 매수는 높은 가격, 매도는 낮은 가격")
        void betterPriceWinsOverEarlierTime() {
            apply(commands.limit("early", Side.BUY, 99_000_000, ONE_BTC));
            apply(commands.limit("aggressive", Side.BUY, 100_000_000, ONE_BTC));

            List<EngineEvent> events = apply(commands.limit("taker", Side.SELL, 99_000_000, ONE_BTC));

            assertThat(trades(events)).singleElement()
                    .extracting(EngineEvent.TradeExecuted::makerUserId)
                    .isEqualTo("aggressive");
        }
    }

    @Nested
    @DisplayName("유효 조건")
    class TimeInForceRules {

        @Test
        @DisplayName("IOC 는 체결 가능한 만큼만 체결하고 잔량을 취소한다")
        void iocCancelsRemainder() {
            apply(commands.limit("maker", Side.SELL, 100_000_000, ONE_BTC / 2));
            List<EngineEvent> events = apply(
                    commands.limit("taker", Side.BUY, 100_000_000, ONE_BTC, TimeInForce.IOC));

            assertThat(trades(events)).hasSize(1);
            assertThat(events).last().isInstanceOfSatisfying(EngineEvent.OrderCanceled.class, canceled -> {
                assertThat(canceled.remainingQuantity()).isEqualTo(ONE_BTC / 2);
                assertThat(canceled.cause()).isEqualTo(EngineEvent.CancelCause.IOC_REMAINDER);
            });
            assertThat(engine.restingOrderCount()).isZero();
        }

        @Test
        @DisplayName("FOK 는 전량 체결이 불가능하면 한 건도 체결하지 않는다")
        void fokRejectsWhenNotFullyFillable() {
            apply(commands.limit("maker", Side.SELL, 100_000_000, ONE_BTC / 2));
            List<EngineEvent> events = apply(
                    commands.limit("taker", Side.BUY, 100_000_000, ONE_BTC, TimeInForce.FOK));

            assertThat(trades(events)).isEmpty();
            assertThat(events).singleElement()
                    .isInstanceOfSatisfying(EngineEvent.OrderRejected.class, rejected ->
                            assertThat(rejected.reason()).isEqualTo(RejectReason.FOK_NOT_FILLABLE));
            // 호가창은 손대지 않았다
            assertThat(engine.depth(5).asks().getFirst().quantity()).isEqualTo(ONE_BTC / 2);
        }

        @Test
        @DisplayName("FOK 는 전량 체결 가능하면 그대로 체결된다")
        void fokFillsWhenFullyFillable() {
            apply(commands.limit("m1", Side.SELL, 100_000_000, ONE_BTC / 2));
            apply(commands.limit("m2", Side.SELL, 100_000_000, ONE_BTC / 2));

            List<EngineEvent> events = apply(
                    commands.limit("taker", Side.BUY, 100_000_000, ONE_BTC, TimeInForce.FOK));

            assertThat(trades(events)).hasSize(2);
            assertThat(engine.restingOrderCount()).isZero();
        }
    }

    @Nested
    @DisplayName("시장가 주문")
    class MarketOrders {

        @Test
        @DisplayName("가격 제한 없이 반대편 호가를 쓸어 담는다")
        void sweepsBook() {
            apply(commands.limit("m1", Side.SELL, 100_000_000, ONE_BTC));
            apply(commands.limit("m2", Side.SELL, 200_000_000, ONE_BTC));

            List<EngineEvent> events = apply(commands.market("taker", Side.BUY, ONE_BTC * 2));

            assertThat(trades(events))
                    .extracting(EngineEvent.TradeExecuted::price)
                    .containsExactly(100_000_000L, 200_000_000L);
        }

        @Test
        @DisplayName("유동성이 모자라면 남은 수량은 취소된다")
        void cancelsRemainderWhenLiquidityRunsOut() {
            apply(commands.limit("maker", Side.SELL, 100_000_000, ONE_BTC));
            List<EngineEvent> events = apply(commands.market("taker", Side.BUY, ONE_BTC * 3));

            assertThat(events).last().isInstanceOfSatisfying(EngineEvent.OrderCanceled.class, canceled -> {
                assertThat(canceled.remainingQuantity()).isEqualTo(ONE_BTC * 2);
                assertThat(canceled.cause()).isEqualTo(EngineEvent.CancelCause.MARKET_REMAINDER);
            });
            // 시장가는 절대 호가창에 남지 않는다
            assertThat(engine.restingOrderCount()).isZero();
        }

        @Test
        @DisplayName("반대편이 비어 있으면 거절한다")
        void rejectedWhenBookIsEmpty() {
            List<EngineEvent> events = apply(commands.market("taker", Side.BUY, ONE_BTC));

            assertThat(events).singleElement()
                    .isInstanceOfSatisfying(EngineEvent.OrderRejected.class, rejected ->
                            assertThat(rejected.reason()).isEqualTo(RejectReason.NO_LIQUIDITY));
        }
    }

    @Nested
    @DisplayName("취소와 거절")
    class CancellationAndRejection {

        @Test
        @DisplayName("취소하면 잔량이 호가창에서 빠진다")
        void cancelRemovesRestingOrder() {
            apply(commands.limit("maker", Side.BUY, 100_000_000, ONE_BTC));
            long orderId = commands.lastOrderId();

            List<EngineEvent> events = apply(commands.cancel("maker", orderId));

            assertThat(events).singleElement()
                    .isInstanceOfSatisfying(EngineEvent.OrderCanceled.class, canceled -> {
                        assertThat(canceled.remainingQuantity()).isEqualTo(ONE_BTC);
                        assertThat(canceled.cause()).isEqualTo(EngineEvent.CancelCause.USER_REQUESTED);
                    });
            assertThat(engine.restingOrderCount()).isZero();
            assertThat(engine.depth(5).bestBid()).isNull();
        }

        @Test
        @DisplayName("남의 주문은 취소할 수 없다")
        void cannotCancelAnotherUsersOrder() {
            apply(commands.limit("owner", Side.BUY, 100_000_000, ONE_BTC));
            long orderId = commands.lastOrderId();

            List<EngineEvent> events = apply(commands.cancel("intruder", orderId));

            assertThat(events).singleElement()
                    .isInstanceOfSatisfying(EngineEvent.OrderRejected.class, rejected ->
                            assertThat(rejected.reason()).isEqualTo(RejectReason.NOT_ORDER_OWNER));
            assertThat(engine.restingOrderCount()).isEqualTo(1);
        }

        @Test
        @DisplayName("이미 사라진 주문의 취소는 거절된다")
        void cancelingUnknownOrderIsRejected() {
            List<EngineEvent> events = apply(commands.cancel("someone", 9999L));

            assertThat(events).singleElement()
                    .isInstanceOfSatisfying(EngineEvent.OrderRejected.class, rejected ->
                            assertThat(rejected.reason()).isEqualTo(RejectReason.ORDER_NOT_FOUND));
        }

        @Test
        @DisplayName("같은 주문 id 를 두 번 올릴 수 없다")
        void rejectsDuplicateOrderId() {
            Command.PlaceOrder first = commands.limit("u", Side.BUY, 100_000_000, ONE_BTC);
            apply(first);

            Command.PlaceOrder duplicate = new Command.PlaceOrder(
                    first.sequence() + 100, first.timestamp() + 1, first.orderId(),
                    first.clientOrderId(), first.userId(), first.side(), first.type(),
                    first.timeInForce(), first.price(), first.quantity());

            assertThat(apply(duplicate)).singleElement()
                    .isInstanceOfSatisfying(EngineEvent.OrderRejected.class, rejected ->
                            assertThat(rejected.reason()).isEqualTo(RejectReason.DUPLICATE_ORDER_ID));
        }

        @Test
        @DisplayName("수량이 0 이하면 거절한다")
        void rejectsNonPositiveQuantity() {
            assertThat(apply(commands.limit("u", Side.BUY, 100_000_000, 0))).singleElement()
                    .isInstanceOfSatisfying(EngineEvent.OrderRejected.class, rejected ->
                            assertThat(rejected.reason()).isEqualTo(RejectReason.INVALID_QUANTITY));
        }
    }
}
