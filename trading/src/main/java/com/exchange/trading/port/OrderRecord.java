package com.exchange.trading.port;

import com.exchange.engine.OrderType;
import com.exchange.engine.Side;
import com.exchange.engine.TimeInForce;
import com.exchange.ledger.domain.Money;
import com.exchange.trading.domain.OrderRejectReason;
import com.exchange.trading.domain.OrderStatus;

import java.time.Instant;

/**
 * 저장된 주문. {@code id} 가 곧 매칭 엔진의 주문 id 다.
 *
 * @param lockedTotal 접수 시 묶어 둔 자금
 * @param lockedUsed  체결로 실제 소진된 자금
 */
public record OrderRecord(
        long id,
        String clientOrderId,
        String userId,
        String symbolId,
        Side side,
        OrderType type,
        TimeInForce timeInForce,
        long price,
        long quantity,
        long filledQuantity,
        Money lockedTotal,
        Money lockedUsed,
        OrderStatus status,
        OrderRejectReason rejectReason,
        Long sequence,
        Instant createdAt,
        Instant updatedAt) {

    public long remainingQuantity() {
        return quantity - filledQuantity;
    }

    /**
     * 아직 묶여 있는 자금. 주문이 끝나면 이만큼을 사용자에게 돌려줘야 한다.
     * <p>
     * 지정가 매수가 지정가보다 싸게 체결되면 차액이 여기에 남는다.
     * 이 금액을 풀지 않으면 사용자 돈이 영원히 잠긴다.
     */
    public Money lockedResidual() {
        return lockedTotal.minus(lockedUsed);
    }
}
