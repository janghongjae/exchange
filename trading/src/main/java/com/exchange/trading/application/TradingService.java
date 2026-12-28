package com.exchange.trading.application;

import com.exchange.engine.Command;
import com.exchange.engine.EngineEvent;
import com.exchange.engine.OrderType;
import com.exchange.engine.Side;
import com.exchange.ledger.application.LedgerService;
import com.exchange.ledger.domain.InsufficientFundsException;
import com.exchange.ledger.domain.Money;
import com.exchange.trading.domain.OrderRejectReason;
import com.exchange.trading.domain.OrderStatus;
import com.exchange.trading.domain.SymbolRegistry;
import com.exchange.trading.domain.TradingSymbol;
import com.exchange.trading.port.NewOrder;
import com.exchange.trading.port.OrderRecord;
import com.exchange.trading.port.OrderRepository;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * 주문 접수·취소의 오케스트레이션.
 *
 * <h2>순서가 전부다</h2>
 * <pre>
 *   1. 주문 레코드 생성   ← client_order_id 유니크로 중복 요청을 여기서 막는다
 *   2. 원장에서 자금 잠금 ← 엔진보다 반드시 먼저
 *   3. 매칭 엔진 투입
 *   4. 이벤트를 원장·주문에 반영
 * </pre>
 * 2번과 3번의 순서를 바꾸면 <b>돈 없는 주문이 체결될 수 있다</b>. 그래서 이 순서는 협상 대상이 아니다.
 * 반대로 2번까지 하고 멈추면 잠금만 남은 주문이 생기는데, 이것은 같은 client_order_id 로
 * 재시도하면 이어서 처리된다(1번이 기존 주문을 돌려주고 2번 잠금은 멱등이다).
 *
 * <h2>아직 메우지 못한 틈</h2>
 * 3번이 끝나고 4번 도중 프로세스가 죽으면 체결은 메모리에만 남고 원장에 반영되지 않는다.
 * 엔진 상태가 메모리에만 있기 때문인데, W4 에서 명령을 WAL 에 먼저 적고 재생하도록 바꾸면 닫힌다.
 */
public final class TradingService {

    private static final int DEFAULT_HISTORY_LIMIT = 100;

    private final SymbolRegistry symbols;
    private final EngineRegistry engines;
    private final OrderRepository orders;
    private final LedgerService ledger;
    private final Clock clock;

    public TradingService(SymbolRegistry symbols, EngineRegistry engines, OrderRepository orders,
                          LedgerService ledger, Clock clock) {
        this.symbols = symbols;
        this.engines = engines;
        this.orders = orders;
        this.ledger = ledger;
        this.clock = clock;
    }

    public OrderResult place(PlaceOrderCommand request) {
        TradingSymbol symbol = symbols.require(request.symbolId());
        Money lockAmount = validateAndComputeLock(symbol, request);
        Instant now = clock.instant();

        OrderRepository.InsertResult inserted = orders.insertIfAbsent(new NewOrder(
                request.clientOrderId(), request.userId(), symbol.id(),
                request.side(), request.type(), request.timeInForce(),
                request.price(), request.quantity(), lockAmount));

        OrderRecord order = inserted.order();
        if (!inserted.created() && order.status() != OrderStatus.NEW) {
            // 이미 끝까지 처리된 요청이다. 아무것도 다시 하지 않는다.
            return OrderResult.replayed(order);
        }

        // 자금 잠금. 엔진보다 먼저. 참조 키가 주문 id 이므로 재시도해도 두 번 잠기지 않는다.
        try {
            ledger.lockForOrder(order.userId(), order.lockedTotal(), String.valueOf(order.id()), now);
        } catch (InsufficientFundsException e) {
            orders.markRejected(order.id(), OrderRejectReason.INSUFFICIENT_FUNDS, null);
            return OrderResult.processed(require(order.id()), List.of());
        }

        // 엔진 투입과 원장 반영이 한 파이프라인으로 묶여 있다. 반환 시점에는 원장까지 반영이 끝나 있다.
        List<EngineEvent> events = engines.require(symbol.id()).submit(now, sequence ->
                new Command.PlaceOrder(sequence, micros(now), order.id(), order.clientOrderId(),
                        order.userId(), order.side(), order.type(), order.timeInForce(),
                        order.price(), order.quantity()));

        return OrderResult.processed(require(order.id()), events);
    }

    public OrderResult cancel(String userId, long orderId) {
        OrderRecord order = orders.find(orderId)
                .orElseThrow(() -> new OrderNotFoundException(orderId));
        if (!order.userId().equals(userId)) {
            // 남의 주문의 존재 여부도 알려 주지 않는다.
            throw new OrderNotFoundException(orderId);
        }
        if (order.status().isTerminal()) {
            return OrderResult.replayed(order);
        }

        TradingSymbol symbol = symbols.require(order.symbolId());
        Instant now = clock.instant();

        List<EngineEvent> events = engines.require(symbol.id()).submit(now, sequence ->
                new Command.CancelOrder(sequence, micros(now), orderId, userId));

        return OrderResult.processed(require(orderId), events);
    }

    public OrderRecord order(String userId, long orderId) {
        return orders.find(orderId)
                .filter(order -> order.userId().equals(userId))
                .orElseThrow(() -> new OrderNotFoundException(orderId));
    }

    public List<OrderRecord> orders(String userId) {
        return orders.findByUser(userId, DEFAULT_HISTORY_LIMIT);
    }

    /** 호가창 스냅샷. 엔진 스레드에서 읽으므로 일관된 한 시점의 모습이 나온다. */
    public com.exchange.engine.BookDepth depth(String symbolId, int maxLevels) {
        symbols.require(symbolId);
        return engines.require(symbolId).depth(maxLevels);
    }

    public SymbolRegistry symbols() {
        return symbols;
    }

    /**
     * 요청을 검증하고 잠가야 할 금액을 계산한다.
     * <p>
     * 매수는 기준자산(대금)을, 매도는 기초자산(수량)을 잠근다.
     */
    private Money validateAndComputeLock(TradingSymbol symbol, PlaceOrderCommand request) {
        if (request.quantity() <= 0) {
            throw new OrderValidationException(OrderRejectReason.INVALID_QUANTITY,
                    "주문 수량은 0보다 커야 합니다");
        }
        if (request.type() != OrderType.LIMIT) {
            // 시장가 매수는 잠글 금액의 상한이 없다. 지정가 없이 얼마를 묶을지 정할 수 없기 때문이다.
            // 실거래소는 수량 대신 "쓸 금액"을 받아 해결한다. 그 입력 형태는 W5 에서 다룬다.
            throw new OrderValidationException(OrderRejectReason.UNSUPPORTED_ORDER_TYPE,
                    "현재는 지정가 주문만 지원합니다");
        }
        if (request.price() <= 0) {
            throw new OrderValidationException(OrderRejectReason.INVALID_PRICE,
                    "가격은 0보다 커야 합니다");
        }

        Money lockAmount = request.side() == Side.BUY
                ? symbol.quoteAmount(symbol.notional(request.price(), request.quantity()))
                : symbol.baseAmount(request.quantity());

        if (!lockAmount.isPositive()) {
            // 체결대금이 기준자산 최소 단위보다 작은 주문. 잠글 금액이 0이면 분개를 만들 수 없다.
            throw new OrderValidationException(OrderRejectReason.INVALID_QUANTITY,
                    "주문 금액이 너무 작습니다: " + lockAmount);
        }
        return lockAmount;
    }

    private OrderRecord require(long orderId) {
        return orders.find(orderId).orElseThrow(() -> new OrderNotFoundException(orderId));
    }

    private static long micros(Instant instant) {
        return TimeUnit.SECONDS.toMicros(instant.getEpochSecond())
                + TimeUnit.NANOSECONDS.toMicros(instant.getNano());
    }

    public static class OrderNotFoundException extends RuntimeException {
        public OrderNotFoundException(long orderId) {
            super("주문을 찾을 수 없습니다: " + orderId);
        }
    }
}
