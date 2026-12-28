package com.exchange.trading.application;

import com.exchange.trading.domain.SymbolRegistry;
import com.exchange.trading.marketdata.MarketDataSubscriber;

/**
 * 시세 구독 창구. 바깥 계층이 엔진 내부를 직접 만지지 않게 한다.
 */
public final class MarketDataService {

    private static final int MAX_DEPTH_LEVELS = 200;

    private final SymbolRegistry symbols;
    private final EngineRegistry engines;

    public MarketDataService(SymbolRegistry symbols, EngineRegistry engines) {
        this.symbols = symbols;
        this.engines = engines;
    }

    /**
     * 구독을 시작한다. 돌아오면 스냅샷 전송이 끝나 있고, 이후 갱신이 이어진다.
     *
     * @param maxLevels 스냅샷에 담을 호가 단계 수
     */
    public void subscribe(String symbolId, MarketDataSubscriber subscriber, int maxLevels) {
        symbols.require(symbolId);
        engines.require(symbolId).subscribe(subscriber, Math.clamp(maxLevels, 1, MAX_DEPTH_LEVELS));
    }

    public void unsubscribe(String symbolId, String subscriberId) {
        symbols.require(symbolId);
        engines.require(symbolId).unsubscribe(subscriberId);
    }
}
