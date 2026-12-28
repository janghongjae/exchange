package com.exchange.engine;

import java.util.List;

/**
 * 호가창 스냅샷. 테스트 검증과 W5 의 WebSocket 피드가 같은 표현을 쓴다.
 *
 * @param bids 매수 호가, 높은 가격부터
 * @param asks 매도 호가, 낮은 가격부터
 */
public record BookDepth(List<Level> bids, List<Level> asks) {

    public BookDepth {
        bids = List.copyOf(bids);
        asks = List.copyOf(asks);
    }

    public record Level(long price, long quantity, int orderCount) {
    }

    public Long bestBid() {
        return bids.isEmpty() ? null : bids.getFirst().price();
    }

    public Long bestAsk() {
        return asks.isEmpty() ? null : asks.getFirst().price();
    }
}
