package com.exchange.api.web;

import com.exchange.engine.BookChange;
import com.exchange.engine.BookDepth;
import com.exchange.engine.Side;
import com.exchange.trading.marketdata.BookSnapshot;
import com.exchange.trading.marketdata.BookUpdate;
import com.exchange.trading.marketdata.TradeTick;

import java.util.List;

/**
 * WebSocket 으로 오가는 메시지.
 * <p>
 * 내부 타입을 그대로 내보내지 않는다. 내부 구조를 바꿀 때마다 공개 계약이 깨지면 안 되기 때문이다.
 */
public final class MarketDataMessages {

    private MarketDataMessages() {
    }

    /** 클라이언트 → 서버. {@code {"type":"subscribe","symbol":"KRW-BTC"}} */
    public record ClientCommand(String type, String symbol, Integer levels) {
    }

    public record LevelPayload(long price, long quantity, int orderCount) {

        static LevelPayload of(BookDepth.Level level) {
            return new LevelPayload(level.price(), level.quantity(), level.orderCount());
        }
    }

    /** 가격대의 최종 상태. {@code quantity} 가 0 이면 그 호가는 사라졌다는 뜻이다. */
    public record ChangePayload(Side side, long price, long quantity, int orderCount) {

        static ChangePayload of(BookChange change) {
            return new ChangePayload(change.side(), change.price(), change.quantity(), change.orderCount());
        }
    }

    public record TradePayload(long tradeId, long price, long quantity, Side takerSide, long timestamp) {

        static TradePayload of(TradeTick tick) {
            return new TradePayload(tick.tradeId(), tick.price(), tick.quantity(),
                    tick.takerSide(), tick.timestamp());
        }
    }

    /**
     * 구독 직후 한 번. 이어지는 갱신은 {@code updateId + 1} 부터 온다.
     */
    public record SnapshotMessage(String type, String symbol, long updateId, long sequence,
                                  List<LevelPayload> bids, List<LevelPayload> asks) {

        public static SnapshotMessage of(BookSnapshot snapshot) {
            return new SnapshotMessage("snapshot", snapshot.symbol(),
                    snapshot.updateId(), snapshot.sequence(),
                    snapshot.depth().bids().stream().map(LevelPayload::of).toList(),
                    snapshot.depth().asks().stream().map(LevelPayload::of).toList());
        }
    }

    /**
     * 시세 변화. {@code updateId} 가 건너뛰면 갱신을 놓친 것이므로 재구독해야 한다.
     */
    public record UpdateMessage(String type, String symbol, long updateId, long sequence,
                                List<ChangePayload> changes, List<TradePayload> trades) {

        public static UpdateMessage of(BookUpdate update) {
            return new UpdateMessage("update", update.symbol(), update.updateId(), update.sequence(),
                    update.changes().stream().map(ChangePayload::of).toList(),
                    update.trades().stream().map(TradePayload::of).toList());
        }
    }

    public record ErrorMessage(String type, String error, String message) {

        public static ErrorMessage of(String error, String message) {
            return new ErrorMessage("error", error, message);
        }
    }
}
