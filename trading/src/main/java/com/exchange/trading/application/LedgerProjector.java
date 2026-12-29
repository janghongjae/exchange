package com.exchange.trading.application;

import com.exchange.engine.Command;
import com.exchange.engine.EngineEvent;
import com.exchange.engine.Side;
import com.exchange.ledger.application.LedgerService;
import com.exchange.ledger.application.TradeSettlement;
import com.exchange.ledger.domain.AccountKey;
import com.exchange.ledger.domain.Asset;
import com.exchange.ledger.domain.Money;
import com.exchange.ledger.port.LedgerRepository;
import com.exchange.trading.domain.OrderRejectReason;
import com.exchange.trading.domain.OrderStatus;
import com.exchange.trading.domain.TradingSymbol;
import com.exchange.trading.port.CheckpointStore;
import com.exchange.trading.port.OrderRecord;
import com.exchange.trading.port.OrderRepository;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.Map;

/**
 * 엔진 이벤트를 원장 분개와 주문 상태로 옮긴다. 엔진과 원장이 만나는 유일한 지점이다.
 *
 * <h2>왜 보상 트랜잭션이 필요 없는가</h2>
 * 엔진(메모리)과 원장(PostgreSQL)은 서로 다른 저장소라 하나의 트랜잭션으로 묶을 수 없다.
 * 대신 두 가지 성질로 정합성을 확보한다.
 * <ul>
 *   <li><b>자금을 먼저 잠근다.</b> 체결이 일어난 시점에 필요한 돈은 이미 확보되어 있다.</li>
 *   <li><b>모든 원장 기록이 멱등이다.</b> 같은 이벤트를 몇 번 흘려도 원장은 한 번만 움직인다.</li>
 * </ul>
 *
 * <h2>명령 하나 = 트랜잭션 하나</h2>
 * 한 명령에서 나온 모든 이벤트의 반영과 체크포인트 전진을 <b>하나의 DB 트랜잭션</b>에 담는다.
 * 원장 분개는 참조 키로 멱등이지만 주문의 체결 수량은 "더하기"라서,
 * "반영은 됐는데 체크포인트는 안 올라간" 상태로 재생하면 수량이 두 배가 된다.
 * 둘을 원자적으로 묶어 그 상태 자체를 없앴다.
 * <p>
 * 재생 시 체크포인트 이하의 명령은 통째로 건너뛴다. 덕분에 <b>재생이 몇 번 일어나도 결과가 같다</b>.
 *
 * <h2>순서</h2>
 * 이 클래스는 호출 순서가 곧 엔진의 시퀀스 순서라는 전제 위에 있다.
 * 체결보다 취소가 먼저 반영되면 아직 정산되지 않은 자금까지 잠금 해제 대상이 된다.
 * 그 순서는 {@link SymbolEngine} 의 단일 투영 스레드가 보장한다.
 */
public final class LedgerProjector implements EventProjection {

    private final LedgerService ledger;
    private final LedgerRepository ledgerRepository;
    private final OrderRepository orders;
    private final CheckpointStore checkpoints;
    private final TransactionTemplate transaction;

    /** 투영 스레드만 읽고 쓰므로 동기화하지 않는다. DB 왕복을 줄이기 위한 캐시다. */
    private final Map<String, Long> projectedSequences = new HashMap<>();

    public LedgerProjector(LedgerService ledger, OrderRepository orders,
                           CheckpointStore checkpoints, DataSource dataSource) {
        this.ledger = ledger;
        this.ledgerRepository = ledger.repository();
        this.orders = orders;
        this.checkpoints = checkpoints;
        this.transaction = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
    }

    /**
     * 묶음을 하나의 트랜잭션으로 반영한다.
     * <p>
     * 트랜잭션 시작·커밋, 잔고 잠금, 체크포인트 전진이 <b>묶음당 한 번</b>이다.
     * 명령마다 치르던 고정 비용이 묶음 크기만큼 나뉜다.
     * 묶음 전체가 한 트랜잭션이므로 "일부만 반영되고 체크포인트는 올라간" 상태도 생길 수 없다.
     */
    @Override
    public void project(TradingSymbol symbol, List<ProjectedCommand> batch) {
        long alreadyProjected = projectedSequences.computeIfAbsent(
                symbol.id(), checkpoints::projectedSequence);

        // 재생 중이라면 이미 반영이 끝난 앞부분을 통째로 건너뛴다.
        List<ProjectedCommand> pending = batch.stream()
                .filter(unit -> unit.sequence() > alreadyProjected)
                .toList();
        if (pending.isEmpty()) {
            return;
        }

        // 묶음 전체가 건드릴 계정의 합집합. 같은 계정이 여러 번 나와도 한 번만 잠근다.
        Set<AccountKey> keys = new LinkedHashSet<>();
        for (ProjectedCommand unit : pending) {
            keys.addAll(accountsTouchedBy(symbol, unit.events()));
        }
        // 트랜잭션 밖에서 계정을 먼저 만들어 둔다. 트랜잭션이 롤백될 때
        // 존재하지 않는 계정 id 가 캐시에 남는 것을 막기 위해서다.
        List<Long> accountIds = ledgerRepository.ensureAccounts(keys);

        long lastSequence = pending.getLast().sequence();
        transaction.executeWithoutResult(status -> {
            // 이 트랜잭션이 건드릴 잔고 행을 전부 오름차순으로 먼저 잠근다.
            // 분개마다 잠그면 누적되는 잠금 순서가 보장되지 않아 교착이 난다. 실제로 났었다.
            ledgerRepository.lockBalances(accountIds);

            for (ProjectedCommand unit : pending) {
                Instant at = Timestamps.toInstant(unit.command().timestamp());
                for (EngineEvent event : unit.events()) {
                    apply(symbol, event, at);
                }
            }
            checkpoints.advance(symbol.id(), lastSequence);
        });
        projectedSequences.put(symbol.id(), lastSequence);
    }

    /**
     * 이 명령이 건드릴 수 있는 모든 계정.
     * <p>
     * 실제로 움직이는 계정보다 넓게 잡는다. 관여하는 사용자의 두 자산에 대해
     * 가용·잠금 계정을 모두 포함한다. 정확히 좁히려다 하나라도 빠뜨리면,
     * 트랜잭션 도중에 잠기지 않은 행을 새로 잠그게 되어 순서 보장이 깨진다.
     * 조금 넓게 잡는 쪽이 안전하다.
     */
    private Set<AccountKey> accountsTouchedBy(TradingSymbol symbol, List<EngineEvent> events) {
        Set<AccountKey> keys = new LinkedHashSet<>();
        for (EngineEvent event : events) {
            switch (event) {
                case EngineEvent.TradeExecuted trade -> {
                    addUserAccounts(keys, symbol, trade.takerUserId());
                    addUserAccounts(keys, symbol, trade.makerUserId());
                    keys.add(AccountKey.feeIncome(symbol.base()));
                    keys.add(AccountKey.feeIncome(symbol.quote()));
                }
                // 이벤트가 사용자 id 를 들고 있다. 계정을 알아내려고 주문을 다시 조회할 이유가 없다.
                case EngineEvent.OrderCanceled canceled ->
                        addUserAccounts(keys, symbol, canceled.userId());
                case EngineEvent.OrderRejected rejected -> {
                    if (touchesLedger(rejected)) {
                        addUserAccounts(keys, symbol, rejected.userId());
                    }
                }
                case EngineEvent.OrderAccepted ignored -> {
                    // 접수만으로는 원장이 움직이지 않는다.
                }
            }
        }
        return keys;
    }

    private void addUserAccounts(Set<AccountKey> keys, TradingSymbol symbol, String userId) {
        for (Asset asset : List.of(symbol.base(), symbol.quote())) {
            keys.add(AccountKey.userAvailable(userId, asset));
            keys.add(AccountKey.userLocked(userId, asset));
        }
    }

    private void apply(TradingSymbol symbol, EngineEvent event, Instant at) {
        switch (event) {
            case EngineEvent.OrderAccepted accepted -> orders.markOpen(accepted.orderId(), accepted.sequence());
            case EngineEvent.OrderRejected rejected -> onRejected(rejected, at);
            case EngineEvent.TradeExecuted trade -> onTrade(symbol, trade, at);
            case EngineEvent.OrderCanceled canceled -> onCanceled(canceled, at);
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
        if (!touchesLedger(rejected)) {
            return;
        }
        // NEW 일 때만 바뀌고, 바뀐 행을 그대로 돌려받는다. 상태를 확인하려고 먼저 조회하지 않는다.
        orders.markRejected(rejected.orderId(), OrderRejectReason.ENGINE_REJECTED, rejected.sequence())
                .ifPresent(order -> releaseResidual(order, at));
    }

    /** 이 거절이 원장을 움직여야 하는 종류인지. */
    private boolean touchesLedger(EngineEvent.OrderRejected rejected) {
        return switch (rejected.reason()) {
            // 같은 주문이 이미 엔진에 들어가 있다는 뜻이다. 주문은 살아 있으므로 자금을 풀면 안 된다.
            case DUPLICATE_ORDER_ID -> false;
            // 취소 명령에 대한 거절이다. 대상 주문의 상태를 건드릴 이유가 없다.
            case ORDER_NOT_FOUND, NOT_ORDER_OWNER -> false;
            // 접수 자체가 거부되었다. 잠근 자금을 전부 돌려준다.
            default -> true;
        };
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
        // 갱신된 주문을 그대로 돌려받으므로, 잔여 잠금을 풀어야 하는지 다시 조회하지 않아도 된다.
        releaseResidualIfFilled(orders.applyFill(buyerOrderId, trade.quantity(), quoteAmount), at);
        releaseResidualIfFilled(orders.applyFill(sellerOrderId, trade.quantity(), baseAmount), at);
    }

    private void onCanceled(EngineEvent.OrderCanceled canceled, Instant at) {
        orders.close(canceled.orderId(), OrderStatus.CANCELED)
                .ifPresent(order -> releaseResidual(order, at));
    }

    private void releaseResidualIfFilled(OrderRecord order, Instant at) {
        if (order.status() == OrderStatus.FILLED) {
            releaseResidual(order, at);
        }
    }

    /**
     * 주문이 물고 있던 잔여 자금을 가용 잔고로 되돌린다.
     * <p>
     * 참조 키가 주문 id 이므로 주문 하나당 해제는 최대 한 번만 일어난다.
     * 여러 경로(체결 완료, 취소, 거절)에서 호출되어도 안전하다.
     */
    private void releaseResidual(OrderRecord order, Instant at) {
        Money residual = order.lockedResidual();
        if (residual.isPositive()) {
            ledger.unlock(order.userId(), residual, String.valueOf(order.id()), at);
        }
    }
}
