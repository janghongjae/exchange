package com.exchange.trading.application;

import com.exchange.engine.EngineEvent;
import com.exchange.engine.Side;
import com.exchange.ledger.application.LedgerService;
import com.exchange.ledger.application.TradeSettlement;
import com.exchange.ledger.domain.Money;
import com.exchange.trading.domain.OrderRejectReason;
import com.exchange.trading.domain.OrderStatus;
import com.exchange.trading.domain.TradingSymbol;
import com.exchange.trading.port.OrderRecord;
import com.exchange.trading.port.OrderRepository;

import java.time.Instant;
import java.util.List;

/**
 * 엔진 이벤트를 원장 분개와 주문 상태로 옮긴다. 엔진과 원장이 만나는 유일한 지점이다.
 *
 * <h2>왜 보상 트랜잭션이 필요 없는가</h2>
 * 엔진(메모리)과 원장(PostgreSQL)은 서로 다른 저장소라 하나의 트랜잭션으로 묶을 수 없다.
 * 대신 두 가지 성질로 정합성을 확보한다.
 * <ul>
 *   <li><b>자금을 먼저 잠근다.</b> 주문이 엔진에 들어가기 전에 원장에서 잠금이 끝나 있다.
 *       따라서 체결이 일어난 시점에 그 체결에 필요한 돈은 이미 확보되어 있다.</li>
 *   <li><b>모든 원장 기록이 멱등이다.</b> 체결은 {@code 심볼:체결번호}, 잠금 해제는 주문 id 를
 *       참조 키로 쓴다. 같은 이벤트를 몇 번 흘려도 원장은 한 번만 움직인다.</li>
 * </ul>
 * 덕분에 실패 시 되돌리는 대신 <b>그냥 다시 흘리면 된다</b>.
 *
 * <h2>잠금 잔액</h2>
 * 지정가 매수는 지정가 기준으로 자금을 잠그지만 체결은 그보다 싼 maker 가격에 일어날 수 있다.
 * 그 차액은 주문이 끝나는 순간 {@link #releaseResidual} 이 사용자에게 돌려준다.
 * 이 처리를 빠뜨리면 사용자 돈이 영원히 잠긴 채 남는다.
 */
public final class LedgerProjector implements EventProjection {

    private final LedgerService ledger;
    private final OrderRepository orders;

    public LedgerProjector(LedgerService ledger, OrderRepository orders) {
        this.ledger = ledger;
        this.orders = orders;
    }

    @Override
    public void project(TradingSymbol symbol, List<EngineEvent> events, Instant at) {
        for (EngineEvent event : events) {
            switch (event) {
                case EngineEvent.OrderAccepted accepted -> orders.markOpen(accepted.orderId(), accepted.sequence());
                case EngineEvent.OrderRejected rejected -> onRejected(rejected, at);
                case EngineEvent.TradeExecuted trade -> onTrade(symbol, trade, at);
                case EngineEvent.OrderCanceled canceled -> onCanceled(canceled, at);
            }
        }
    }

    /**
     * 엔진이 거절했다. 거절에도 종류가 있고, 전부 "주문 실패"로 취급하면 돈이 잘못 풀린다.
     * <ul>
     *   <li>{@code DUPLICATE_ORDER_ID} — 같은 주문이 이미 엔진에 들어가 있다는 뜻이다.
     *       중단된 주문을 재시도하거나 같은 요청이 동시에 들어오면 정상적으로 발생한다.
     *       주문은 멀쩡히 살아 있으므로 자금을 풀면 <b>체결에 쓸 돈이 사라진다</b>.</li>
     *   <li>{@code ORDER_NOT_FOUND}, {@code NOT_ORDER_OWNER} — 취소 명령에 대한 거절이다.
     *       대상 주문의 상태를 건드릴 이유가 없다.</li>
     *   <li>그 외 — 접수 자체가 거부되었다. 잠근 자금을 전부 돌려준다.</li>
     * </ul>
     */
    private void onRejected(EngineEvent.OrderRejected rejected, Instant at) {
        switch (rejected.reason()) {
            case DUPLICATE_ORDER_ID, ORDER_NOT_FOUND, NOT_ORDER_OWNER -> {
                // 주문 상태도 자금도 건드리지 않는다.
            }
            default -> orders.find(rejected.orderId())
                    .filter(order -> order.status() == OrderStatus.NEW)
                    .ifPresent(order -> {
                        orders.markRejected(order.id(), OrderRejectReason.ENGINE_REJECTED,
                                rejected.sequence());
                        releaseResidual(order.id(), at);
                    });
        }
    }

    private void onTrade(TradingSymbol symbol, EngineEvent.TradeExecuted trade, Instant at) {
        boolean takerIsBuyer = trade.takerSide() == Side.BUY;

        String buyerId = takerIsBuyer ? trade.takerUserId() : trade.makerUserId();
        String sellerId = takerIsBuyer ? trade.makerUserId() : trade.takerUserId();
        long buyerOrderId = takerIsBuyer ? trade.takerOrderId() : trade.makerOrderId();
        long sellerOrderId = takerIsBuyer ? trade.makerOrderId() : trade.takerOrderId();

        Money baseAmount = symbol.baseAmount(trade.quantity());
        Money quoteAmount = symbol.quoteAmount(trade.notional());
        // 수수료는 각자 "받는" 자산에서 뗀다. 매수자는 기초자산, 매도자는 기준자산.
        Money buyerFee = symbol.baseAmount(symbol.fees().feeOn(trade.quantity(), takerIsBuyer));
        Money sellerFee = symbol.quoteAmount(symbol.fees().feeOn(trade.notional(), !takerIsBuyer));

        // 체결번호는 심볼 안에서만 유일하다. 원장 참조 키는 전역 유일해야 하므로 심볼을 붙인다.
        String tradeRef = symbol.id() + ":" + trade.tradeId();
        ledger.settleTrade(new TradeSettlement(tradeRef, buyerId, sellerId,
                baseAmount, quoteAmount, buyerFee, sellerFee, at));

        // 매수자는 기준자산을, 매도자는 기초자산을 잠가 두었다.
        orders.applyFill(buyerOrderId, trade.quantity(), quoteAmount);
        orders.applyFill(sellerOrderId, trade.quantity(), baseAmount);

        releaseResidualIfFilled(buyerOrderId, at);
        releaseResidualIfFilled(sellerOrderId, at);
    }

    private void onCanceled(EngineEvent.OrderCanceled canceled, Instant at) {
        orders.close(canceled.orderId(), OrderStatus.CANCELED);
        releaseResidual(canceled.orderId(), at);
    }

    private void releaseResidualIfFilled(long orderId, Instant at) {
        orders.find(orderId)
                .filter(order -> order.status() == OrderStatus.FILLED)
                .ifPresent(order -> releaseResidual(orderId, at));
    }

    /**
     * 주문이 물고 있던 잔여 자금을 가용 잔고로 되돌린다.
     * <p>
     * 참조 키가 주문 id 이므로 주문 하나당 해제는 최대 한 번만 일어난다.
     * 여러 경로(체결 완료, 취소, 거절)에서 호출되어도 안전하다.
     */
    private void releaseResidual(long orderId, Instant at) {
        OrderRecord order = orders.find(orderId).orElseThrow(
                () -> new IllegalStateException("주문을 찾을 수 없습니다: " + orderId));

        Money residual = order.lockedResidual();
        if (residual.isPositive()) {
            ledger.unlock(order.userId(), residual, String.valueOf(orderId), at);
        }
    }
}
