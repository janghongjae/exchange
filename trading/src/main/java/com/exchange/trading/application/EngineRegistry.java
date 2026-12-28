package com.exchange.trading.application;

import com.exchange.trading.domain.SymbolRegistry;
import com.exchange.trading.domain.TradingSymbol;

import java.util.LinkedHashMap;
import java.util.Map;

/** 심볼마다 엔진 하나. 심볼이 늘어나면 스레드도 함께 늘어난다. */
public final class EngineRegistry implements AutoCloseable {

    private final Map<String, SymbolEngine> engines = new LinkedHashMap<>();

    public EngineRegistry(SymbolRegistry symbols, EventProjection projection) {
        for (TradingSymbol symbol : symbols.all()) {
            engines.put(symbol.id(), new SymbolEngine(symbol, projection));
        }
    }

    public SymbolEngine require(String symbolId) {
        SymbolEngine engine = engines.get(symbolId);
        if (engine == null) {
            throw new SymbolRegistry.UnknownSymbolException(symbolId);
        }
        return engine;
    }

    @Override
    public void close() {
        engines.values().forEach(SymbolEngine::close);
    }
}
