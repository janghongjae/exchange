package com.exchange.engine;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;

/**
 * 가격-시간 우선순위 호가창.
 * <p>
 * 가격 우선순위는 {@link TreeMap} 의 정렬이, 시간 우선순위는 {@link PriceLevel} 의 FIFO 큐가 맡는다.
 * 매수는 높은 가격이 먼저, 매도는 낮은 가격이 먼저 나오도록 비교자를 반대로 걸어 두었기 때문에
 * 양쪽 모두 {@code firstEntry()} 가 곧 최우선 호가다. 매칭 코드에 방향 분기가 생기지 않는다.
 * <p>
 * 가격대 조회 O(log n), 같은 가격대 안에서의 체결 O(1).
 * 틱 단위 배열로 O(1) 을 만들 수도 있지만, 가격 범위가 넓은 종목에서 메모리가 감당되지 않아 택하지 않았다.
 * <p>
 * 이 클래스는 동기화되지 않는다. 심볼당 엔진 스레드 하나만 접근한다는 전제 위에 있다.
 */
final class OrderBook {

    private final NavigableMap<Long, PriceLevel> bids = new TreeMap<>(Comparator.reverseOrder());
    private final NavigableMap<Long, PriceLevel> asks = new TreeMap<>();
    private final Map<Long, RestingOrder> byOrderId = new HashMap<>();

    NavigableMap<Long, PriceLevel> levelsOf(Side side) {
        return side == Side.BUY ? bids : asks;
    }

    void register(RestingOrder order) {
        levelsOf(order.side())
                .computeIfAbsent(order.price(), PriceLevel::new)
                .add(order);
        byOrderId.put(order.orderId(), order);
    }

    RestingOrder find(long orderId) {
        return byOrderId.get(orderId);
    }

    boolean contains(long orderId) {
        return byOrderId.containsKey(orderId);
    }

    /** 취소 경로. 가격대에서 빼고, 비면 가격대 자체를 제거한다. */
    void removeOrder(RestingOrder order) {
        NavigableMap<Long, PriceLevel> levels = levelsOf(order.side());
        PriceLevel level = levels.get(order.price());
        if (level != null) {
            level.remove(order);
            if (level.isEmpty()) {
                levels.remove(order.price());
            }
        }
        byOrderId.remove(order.orderId());
    }

    /** 체결로 전량 소진된 maker 를 걷어낸다. */
    void removeFilledHead(PriceLevel level, RestingOrder order) {
        level.pollFilled();
        byOrderId.remove(order.orderId());
    }

    void removeLevelIfEmpty(Side side, PriceLevel level) {
        if (level.isEmpty()) {
            levelsOf(side).remove(level.price());
        }
    }

    Long bestPrice(Side side) {
        NavigableMap<Long, PriceLevel> levels = levelsOf(side);
        return levels.isEmpty() ? null : levels.firstKey();
    }

    int restingOrderCount() {
        return byOrderId.size();
    }

    /**
     * 호가창의 모든 주문을 체결 우선순위 순서로 내보낸다.
     * 이 순서 그대로 다시 넣으면 가격-시간 우선순위가 정확히 복원된다.
     */
    List<EngineSnapshot.RestingOrderState> exportOrders() {
        List<EngineSnapshot.RestingOrderState> exported = new ArrayList<>(byOrderId.size());
        for (NavigableMap<Long, PriceLevel> levels : List.of(bids, asks)) {
            for (PriceLevel level : levels.values()) {
                Iterator<RestingOrder> iterator = level.iterator();
                while (iterator.hasNext()) {
                    RestingOrder order = iterator.next();
                    exported.add(new EngineSnapshot.RestingOrderState(
                            order.orderId(), order.clientOrderId(), order.userId(), order.side(),
                            order.price(), order.quantity(), order.remaining(), order.sequence()));
                }
            }
        }
        return exported;
    }

    BookDepth depth(int maxLevels) {
        return new BookDepth(collect(bids, maxLevels), collect(asks, maxLevels));
    }

    private List<BookDepth.Level> collect(NavigableMap<Long, PriceLevel> levels, int maxLevels) {
        List<BookDepth.Level> result = new ArrayList<>(Math.min(maxLevels, levels.size()));
        for (PriceLevel level : levels.values()) {
            if (result.size() == maxLevels) {
                break;
            }
            result.add(new BookDepth.Level(level.price(), level.totalQuantity(), level.orderCount()));
        }
        return result;
    }
}
