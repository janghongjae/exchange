package com.exchange.engine;

/**
 * 호가창에 올라가 있는 주문. 엔진 스레드 하나만 접근하므로 동기화하지 않는다.
 * <p>
 * 가변 객체인 것은 의도적이다. 체결마다 새 객체를 만들면 체결 경로에서 할당이 발생한다.
 */
final class RestingOrder {

    private final long orderId;
    private final String clientOrderId;
    private final String userId;
    private final Side side;
    private final long price;
    private final long quantity;
    /** 호가창에 들어온 순서. 같은 가격에서는 이 값이 작은 쪽이 먼저 체결된다. */
    private final long sequence;

    private long remaining;

    RestingOrder(long orderId, String clientOrderId, String userId, Side side,
                 long price, long quantity, long sequence) {
        this(orderId, clientOrderId, userId, side, price, quantity, quantity, sequence);
    }

    /** 스냅샷 복원용. 잔량을 직접 지정한다. */
    RestingOrder(long orderId, String clientOrderId, String userId, Side side,
                 long price, long quantity, long remaining, long sequence) {
        this.orderId = orderId;
        this.clientOrderId = clientOrderId;
        this.userId = userId;
        this.side = side;
        this.price = price;
        this.quantity = quantity;
        this.sequence = sequence;
        this.remaining = remaining;
    }

    void reduce(long amount) {
        if (amount <= 0 || amount > remaining) {
            throw new IllegalArgumentException("체결 수량이 잔량을 넘었습니다: %d > %d".formatted(amount, remaining));
        }
        remaining -= amount;
    }

    boolean isFilled() {
        return remaining == 0;
    }

    long orderId() {
        return orderId;
    }

    String clientOrderId() {
        return clientOrderId;
    }

    String userId() {
        return userId;
    }

    Side side() {
        return side;
    }

    long price() {
        return price;
    }

    long quantity() {
        return quantity;
    }

    long sequence() {
        return sequence;
    }

    long remaining() {
        return remaining;
    }

    @Override
    public String toString() {
        return "Order[#%d %s %d@%d remaining=%d]".formatted(orderId, side, quantity, price, remaining);
    }
}
