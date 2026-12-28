package com.exchange.engine;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Set;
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

    /** 마지막 drain 이후 변한 가격대. 실시간 피드의 델타를 만드는 재료다. */
    private final Set<Long> changedBidPrices = new HashSet<>();
    private final Set<Long> changedAskPrices = new HashSet<>();

    NavigableMap<Long, PriceLevel> levelsOf(Side side) {
        return side == Side.BUY ? bids : asks;
    }

    void register(RestingOrder order) {
        levelsOf(order.side())
                .computeIfAbsent(order.price(), PriceLevel::new)
                .add(order);
        byOrderId.put(order.orderId(), order);
        markChanged(order.side(), order.price());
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
        markChanged(order.side(), order.price());
    }

    /** 체결로 전량 소진된 maker 를 걷어낸다. */
    void removeFilledHead(PriceLevel level, RestingOrder order) {
        level.pollFilled();
        byOrderId.remove(order.orderId());
    }

    /** 이 가격대가 바뀌었다고 표시한다. 체결로 잔량만 줄어든 경우 매칭 쪽에서 불러 준다. */
    void markChanged(Side side, long price) {
        (side == Side.BUY ? changedBidPrices : changedAskPrices).add(price);
    }

    /**
     * 마지막 호출 이후 변한 가격대들의 현재 상태를 돌려주고 기록을 비운다.
     * <p>
     * 순서는 가격 오름차순으로 고정한다. 엔진의 결정론이 여기까지 이어져야
     * 같은 명령 스트림이 같은 델타 스트림을 만든다.
     */
    List<BookChange> drainChanges() {
        if (changedBidPrices.isEmpty() && changedAskPrices.isEmpty()) {
            return List.of();
        }
        List<BookChange> changes = new ArrayList<>(changedBidPrices.size() + changedAskPrices.size());
        collectChanges(Side.BUY, changedBidPrices, changes);
        collectChanges(Side.SELL, changedAskPrices, changes);
        changedBidPrices.clear();
        changedAskPrices.clear();
        return changes;
    }

    private void collectChanges(Side side, Set<Long> prices, List<BookChange> out) {
        prices.stream().sorted().forEach(price -> {
            PriceLevel level = levelsOf(side).get(price);
            out.add(level == null || level.isEmpty()
                    ? BookChange.removed(side, price)
                    : new BookChange(side, price, level.totalQuantity(), level.orderCount()));
        });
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
