package com.exchange.trading.domain;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 거래 가능한 심볼 목록. */
public final class SymbolRegistry {

    private final Map<String, TradingSymbol> bySymbolId = new LinkedHashMap<>();

    public SymbolRegistry(Collection<TradingSymbol> symbols) {
        for (TradingSymbol symbol : symbols) {
            if (bySymbolId.put(symbol.id(), symbol) != null) {
                throw new IllegalArgumentException("심볼이 중복되었습니다: " + symbol.id());
            }
        }
    }

    public TradingSymbol require(String symbolId) {
        TradingSymbol symbol = bySymbolId.get(symbolId);
        if (symbol == null) {
            throw new UnknownSymbolException(symbolId);
        }
        return symbol;
    }

    public List<TradingSymbol> all() {
        return List.copyOf(bySymbolId.values());
    }

    public static class UnknownSymbolException extends RuntimeException {
        public UnknownSymbolException(String symbolId) {
            super("알 수 없는 심볼입니다: " + symbolId);
        }
    }
}
