package com.exchange.engine;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;

/**
 * 심볼 하나를 담당하는 매칭 엔진.
 *
 * <h2>단일 스레드</h2>
 * 이 클래스는 동기화되지 않는다. 심볼당 스레드 하나가 {@link #apply(Command)} 를 순차 호출하는 전제다.
 * 락을 쓰지 않는 것이 아니라, 락이 필요한 상황 자체를 만들지 않는다.
 * 가격-시간 우선순위도 덤으로 따라온다 — 입력 순서가 곧 시간 순서이기 때문이다.
 *
 * <h2>결정론</h2>
 * 엔진 안에는 시계도, 난수도, ID 생성기도 없다. 시각과 식별자는 {@link Command} 에 실려 들어오고,
 * 체결 번호만 엔진 상태의 일부로 증가한다. 따라서 같은 명령 스트림은 언제 어디서 흘려도
 * 바이트 단위로 같은 이벤트 스트림을 만든다. W4 의 WAL 재생 복구가 이 성질에 의존한다.
 *
 * <h2>부수효과 없음</h2>
 * {@link #apply(Command)} 는 로그도 남기지 않고 I/O 도 하지 않는다. 상태를 바꾸고 이벤트를 돌려줄 뿐이다.
 */
public final class MatchingEngine {

    private final Symbol symbol;
    private final OrderBook book = new OrderBook();

    private long lastSequence;
    private long nextTradeId = 1L;

    public MatchingEngine(Symbol symbol) {
        this.symbol = symbol;
    }

    /**
     * 스냅샷에서 엔진을 되살린다. 복원된 엔진은 스냅샷을 뜬 시점의 엔진과 구별되지 않는다.
     * <p>
     * 주문을 스냅샷에 담긴 순서대로 다시 넣는다. 그 순서가 곧 체결 우선순위이므로
     * 가격-시간 우선순위가 그대로 살아난다.
     */
    public static MatchingEngine restoredFrom(Symbol symbol, EngineSnapshot snapshot) {
        if (!symbol.id().equals(snapshot.symbolId())) {
            throw new IllegalArgumentException("다른 심볼의 스냅샷입니다: %s != %s"
                    .formatted(symbol.id(), snapshot.symbolId()));
        }
        MatchingEngine engine = new MatchingEngine(symbol);
        for (EngineSnapshot.RestingOrderState state : snapshot.orders()) {
            engine.book.register(new RestingOrder(state.orderId(), state.clientOrderId(),
                    state.userId(), state.side(), state.price(), state.quantity(),
                    state.remaining(), state.sequence()));
        }
        engine.lastSequence = snapshot.lastSequence();
        engine.nextTradeId = snapshot.nextTradeId();
        return engine;
    }

    /**
     * 마지막 호출 이후 바뀐 호가대를 돌려준다. 실시간 피드가 내보낼 델타다.
     * <p>
     * {@link #apply(Command)} 와 짝으로, 같은 스레드에서 매 명령 직후 불러야 한다.
     * 부르지 않으면 변경 기록이 계속 쌓인다.
     */
    public List<BookChange> drainBookChanges() {
        return book.drainChanges();
    }

    /** 현재 상태를 통째로 내보낸다. 엔진 스레드에서만 호출해야 한다. */
    public EngineSnapshot snapshot() {
        return new EngineSnapshot(symbol.id(), lastSequence, nextTradeId, book.exportOrders());
    }

    /**
     * 명령 하나를 처리하고 그로 인해 발생한 이벤트를 순서대로 돌려준다.
     *
     * @throws IllegalStateException 명령 시퀀스가 단조 증가하지 않으면.
     *                               순서가 틀어진 재생은 조용히 틀린 상태를 만들므로 즉시 멈춘다.
     */
    public List<EngineEvent> apply(Command command) {
        if (command.sequence() <= lastSequence) {
            throw new IllegalStateException("명령 시퀀스는 단조 증가해야 합니다: %d 다음에 %d"
                    .formatted(lastSequence, command.sequence()));
        }
        lastSequence = command.sequence();

        return switch (command) {
            case Command.PlaceOrder place -> place(place);
            case Command.CancelOrder cancel -> cancel(cancel);
        };
    }

    private List<EngineEvent> place(Command.PlaceOrder cmd) {
        RejectReason validation = validate(cmd);
        if (validation != null) {
            return List.of(reject(cmd, validation));
        }

        NavigableMap<Long, PriceLevel> opposite = book.levelsOf(cmd.side().opposite());
        long fillable = fillableQuantity(cmd, opposite);

        // 전량 체결이 불가능한 FOK 는 호가창을 건드리기 전에 거절한다.
        if (cmd.timeInForce() == TimeInForce.FOK && fillable < cmd.quantity()) {
            return List.of(reject(cmd, RejectReason.FOK_NOT_FILLABLE));
        }
        if (cmd.type() == OrderType.MARKET && fillable == 0) {
            return List.of(reject(cmd, RejectReason.NO_LIQUIDITY));
        }

        List<EngineEvent> events = new ArrayList<>();
        events.add(new EngineEvent.OrderAccepted(cmd.sequence(), cmd.timestamp(), cmd.orderId(),
                cmd.clientOrderId(), cmd.userId(), cmd.side(), cmd.type(),
                cmd.timeInForce(), cmd.price(), cmd.quantity()));

        long remaining = match(cmd, opposite, events);
        if (remaining == 0) {
            return events;
        }

        if (cmd.type() == OrderType.MARKET) {
            events.add(cancelEvent(cmd, remaining, EngineEvent.CancelCause.MARKET_REMAINDER));
            return events;
        }

        switch (cmd.timeInForce()) {
            case GTC -> rest(cmd, remaining);
            case IOC -> events.add(cancelEvent(cmd, remaining, EngineEvent.CancelCause.IOC_REMAINDER));
            case FOK -> throw new IllegalStateException(
                    "FOK 가 부분 체결로 남았습니다. 선검사가 깨졌습니다: " + cmd.orderId());
        }
        return events;
    }

    private RejectReason validate(Command.PlaceOrder cmd) {
        if (cmd.quantity() <= 0) {
            return RejectReason.INVALID_QUANTITY;
        }
        if (cmd.type() == OrderType.LIMIT && cmd.price() <= 0) {
            return RejectReason.INVALID_PRICE;
        }
        // 시장가는 가격을 갖지 않는다. 값이 실려 오면 호출자의 버그이므로 받아주지 않는다.
        if (cmd.type() == OrderType.MARKET && cmd.price() != 0) {
            return RejectReason.INVALID_PRICE;
        }
        if (book.contains(cmd.orderId())) {
            return RejectReason.DUPLICATE_ORDER_ID;
        }
        return null;
    }

    /** 호가창을 바꾸지 않고, 지금 당장 체결 가능한 수량만 계산한다. FOK 선검사에 쓴다. */
    private long fillableQuantity(Command.PlaceOrder cmd, NavigableMap<Long, PriceLevel> opposite) {
        long fillable = 0;
        for (Map.Entry<Long, PriceLevel> entry : opposite.entrySet()) {
            if (!crosses(cmd, entry.getKey())) {
                break;
            }
            fillable += entry.getValue().totalQuantity();
            if (fillable >= cmd.quantity()) {
                return cmd.quantity();
            }
        }
        return fillable;
    }

    /**
     * 반대편 호가를 최우선 가격부터 소진하며 체결한다.
     *
     * @return 체결되지 않고 남은 수량
     */
    private long match(Command.PlaceOrder cmd, NavigableMap<Long, PriceLevel> opposite,
                       List<EngineEvent> events) {
        long remaining = cmd.quantity();

        while (remaining > 0 && !opposite.isEmpty()) {
            Map.Entry<Long, PriceLevel> best = opposite.firstEntry();
            if (!crosses(cmd, best.getKey())) {
                break;
            }
            PriceLevel level = best.getValue();

            while (remaining > 0 && !level.isEmpty()) {
                RestingOrder maker = level.peek();
                long traded = Math.min(remaining, maker.remaining());

                maker.reduce(traded);
                level.reduce(traded);
                remaining -= traded;

                // 체결가는 호가창에 먼저 있던 쪽의 가격이다.
                long price = maker.price();
                events.add(new EngineEvent.TradeExecuted(
                        cmd.sequence(), cmd.timestamp(), nextTradeId++,
                        price, traded, Notional.notional(price, traded, symbol.quantityScale()),
                        cmd.orderId(), cmd.userId(), cmd.side(),
                        maker.orderId(), maker.userId(), maker.isFilled()));

                if (maker.isFilled()) {
                    book.removeFilledHead(level, maker);
                }
            }
            // 잔량만 줄어든 경우에도 호가는 바뀌었다. 피드가 알아야 한다.
            book.markChanged(cmd.side().opposite(), best.getKey());
            book.removeLevelIfEmpty(cmd.side().opposite(), level);
        }
        return remaining;
    }

    /** 지정가가 해당 호가와 교차하는지. 시장가는 가격 제한이 없으므로 항상 교차한다. */
    private boolean crosses(Command.PlaceOrder cmd, long restingPrice) {
        if (cmd.type() == OrderType.MARKET) {
            return true;
        }
        return cmd.side() == Side.BUY ? cmd.price() >= restingPrice : cmd.price() <= restingPrice;
    }

    private void rest(Command.PlaceOrder cmd, long remaining) {
        RestingOrder order = new RestingOrder(cmd.orderId(), cmd.clientOrderId(), cmd.userId(),
                cmd.side(), cmd.price(), cmd.quantity(), cmd.sequence());
        if (remaining < cmd.quantity()) {
            order.reduce(cmd.quantity() - remaining);
        }
        book.register(order);
    }

    private List<EngineEvent> cancel(Command.CancelOrder cmd) {
        RestingOrder order = book.find(cmd.orderId());
        if (order == null) {
            return List.of(new EngineEvent.OrderRejected(cmd.sequence(), cmd.timestamp(),
                    cmd.orderId(), "", cmd.userId(), RejectReason.ORDER_NOT_FOUND));
        }
        if (!order.userId().equals(cmd.userId())) {
            return List.of(new EngineEvent.OrderRejected(cmd.sequence(), cmd.timestamp(),
                    cmd.orderId(), order.clientOrderId(), cmd.userId(), RejectReason.NOT_ORDER_OWNER));
        }

        long remaining = order.remaining();
        book.removeOrder(order);
        return List.of(new EngineEvent.OrderCanceled(cmd.sequence(), cmd.timestamp(),
                cmd.orderId(), order.userId(), remaining, EngineEvent.CancelCause.USER_REQUESTED));
    }

    private EngineEvent.OrderRejected reject(Command.PlaceOrder cmd, RejectReason reason) {
        return new EngineEvent.OrderRejected(cmd.sequence(), cmd.timestamp(), cmd.orderId(),
                cmd.clientOrderId(), cmd.userId(), reason);
    }

    private EngineEvent.OrderCanceled cancelEvent(Command.PlaceOrder cmd, long remaining,
                                                  EngineEvent.CancelCause cause) {
        return new EngineEvent.OrderCanceled(cmd.sequence(), cmd.timestamp(), cmd.orderId(),
                cmd.userId(), remaining, cause);
    }

    public BookDepth depth(int maxLevels) {
        return book.depth(maxLevels);
    }

    public Symbol symbol() {
        return symbol;
    }

    public long lastSequence() {
        return lastSequence;
    }

    public int restingOrderCount() {
        return book.restingOrderCount();
    }
}
