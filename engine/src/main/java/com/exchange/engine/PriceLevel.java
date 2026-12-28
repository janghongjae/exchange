package com.exchange.engine;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Iterator;

/**
 * 같은 가격의 주문들이 들어온 순서대로 줄 서 있는 큐.
 * <p>
 * 시간 우선순위는 자료구조가 보장한다. 큐의 앞에서 꺼내 체결하고 뒤에 추가하므로,
 * 코드 어디에도 "먼저 들어온 것을 먼저" 라는 비교 로직이 없다.
 */
final class PriceLevel {

    private final long price;
    private final Deque<RestingOrder> queue = new ArrayDeque<>();
    /** 이 가격대의 잔량 합. 깊이 조회에서 큐를 순회하지 않기 위해 유지한다. */
    private long totalQuantity;

    PriceLevel(long price) {
        this.price = price;
    }

    void add(RestingOrder order) {
        queue.addLast(order);
        totalQuantity += order.remaining();
    }

    RestingOrder peek() {
        return queue.peekFirst();
    }

    void pollFilled() {
        queue.pollFirst();
    }

    boolean remove(RestingOrder order) {
        boolean removed = queue.remove(order);
        if (removed) {
            totalQuantity -= order.remaining();
        }
        return removed;
    }

    void reduce(long amount) {
        totalQuantity -= amount;
    }

    boolean isEmpty() {
        return queue.isEmpty();
    }

    long price() {
        return price;
    }

    long totalQuantity() {
        return totalQuantity;
    }

    int orderCount() {
        return queue.size();
    }

    Iterator<RestingOrder> iterator() {
        return queue.iterator();
    }
}
