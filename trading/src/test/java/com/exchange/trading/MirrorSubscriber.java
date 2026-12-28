package com.exchange.trading;

import com.exchange.engine.BookChange;
import com.exchange.engine.BookDepth;
import com.exchange.engine.Side;
import com.exchange.trading.marketdata.BookSnapshot;
import com.exchange.trading.marketdata.BookUpdate;
import com.exchange.trading.marketdata.MarketDataSubscriber;
import com.exchange.trading.marketdata.TradeTick;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 구독자 입장에서 스냅샷 + 갱신만으로 호가창을 따라 그린다.
 * <p>
 * 실제 클라이언트가 해야 할 일을 그대로 한다 — 스냅샷으로 시작하고,
 * 갱신 번호가 이어지는지 확인하며, 가격대의 최종 상태를 반영한다.
 */
final class MirrorSubscriber implements MarketDataSubscriber {

    private final String id;
    private final Map<Long, Long> bids = new TreeMap<>(Comparator.reverseOrder());
    private final Map<Long, Long> asks = new TreeMap<>();
    private final List<TradeTick> trades = new ArrayList<>();

    private long expectedUpdateId = -1;
    private String gapReason;
    private String disconnectReason;
    private int updatesApplied;

    MirrorSubscriber(String id) {
        this.id = id;
    }

    @Override
    public String id() {
        return id;
    }

    @Override
    public void onSnapshot(BookSnapshot snapshot) {
        bids.clear();
        asks.clear();
        for (BookDepth.Level level : snapshot.depth().bids()) {
            bids.put(level.price(), level.quantity());
        }
        for (BookDepth.Level level : snapshot.depth().asks()) {
            asks.put(level.price(), level.quantity());
        }
        expectedUpdateId = snapshot.updateId() + 1;
    }

    @Override
    public void onUpdate(BookUpdate update) {
        if (expectedUpdateId >= 0 && update.updateId() != expectedUpdateId && gapReason == null) {
            gapReason = "갱신 번호가 %d 여야 하는데 %d 가 왔다".formatted(expectedUpdateId, update.updateId());
        }
        expectedUpdateId = update.updateId() + 1;
        updatesApplied++;

        for (BookChange change : update.changes()) {
            Map<Long, Long> side = change.side() == Side.BUY ? bids : asks;
            if (change.isRemoval()) {
                side.remove(change.price());
            } else {
                side.put(change.price(), change.quantity());
            }
        }
        trades.addAll(update.trades());
    }

    @Override
    public void onDisconnect(String reason) {
        disconnectReason = reason;
    }

    /** 스냅샷을 받은 적이 없으면 아직 구독이 시작되지 않은 것이다. */
    boolean hasSnapshot() {
        return expectedUpdateId >= 0;
    }

    String gapReason() {
        return gapReason;
    }

    String disconnectReason() {
        return disconnectReason;
    }

    int updatesApplied() {
        return updatesApplied;
    }

    List<TradeTick> trades() {
        return List.copyOf(trades);
    }

    /** 호가창을 "가격:수량" 목록으로. 비교하기 쉬운 형태다. */
    List<String> bidLines() {
        return lines(bids);
    }

    List<String> askLines() {
        return lines(asks);
    }

    private List<String> lines(Map<Long, Long> side) {
        return side.entrySet().stream().map(e -> e.getKey() + ":" + e.getValue()).toList();
    }

    static List<String> linesOf(List<BookDepth.Level> levels) {
        return levels.stream().map(level -> level.price() + ":" + level.quantity()).toList();
    }
}
