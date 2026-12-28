package com.exchange.trading.port;

import com.exchange.ledger.domain.Money;
import com.exchange.trading.domain.OrderRejectReason;
import com.exchange.trading.domain.OrderStatus;

import java.util.List;
import java.util.Optional;

/** 주문 저장소 포트. */
public interface OrderRepository {

    /**
     * 주문을 만든다. 같은 {@code (userId, clientOrderId)} 가 이미 있으면 아무것도 바꾸지 않고
     * 기존 주문을 돌려준다. 네트워크 재시도가 주문을 복제하지 못하게 하는 지점이다.
     */
    InsertResult insertIfAbsent(NewOrder order);

    Optional<OrderRecord> find(long orderId);

    Optional<OrderRecord> findByClientOrderId(String userId, String clientOrderId);

    List<OrderRecord> findByUser(String userId, int limit);

    /** 호가창에 남아 있어야 할 주문들. 엔진과의 교차 대사에 쓴다. */
    List<OrderRecord> findResting(String symbolId);

    /** 엔진이 접수했다. */
    void markOpen(long orderId, long sequence);

    /** 엔진에 들어가지 못했거나 엔진이 거절했다. */
    void markRejected(long orderId, OrderRejectReason reason, Long sequence);

    /** 체결을 반영한다. 체결 수량과 소진된 잠금액을 더한다. */
    void applyFill(long orderId, long filledQuantity, Money lockedUsed);

    /** 주문을 종료 상태로 바꾼다. */
    void close(long orderId, OrderStatus status);

    /**
     * @param created false 면 같은 요청이 이미 처리된 적이 있다는 뜻이다.
     */
    record InsertResult(OrderRecord order, boolean created) {
    }
}
