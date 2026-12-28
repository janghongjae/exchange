package com.exchange.trading.application;

import com.exchange.trading.domain.SymbolRegistry;
import com.exchange.trading.domain.TradingSymbol;
import com.exchange.wal.SymbolJournal;

import java.util.LinkedHashMap;
import java.util.Map;

/** 심볼마다 엔진 하나. 심볼이 늘어나면 스레드도 저널 파일도 함께 늘어난다. */
public final class EngineRegistry implements AutoCloseable {

    private final Map<String, SymbolEngine> engines = new LinkedHashMap<>();

    public EngineRegistry(SymbolRegistry symbols, EventProjection projection, JournalConfig config) {
        try {
            for (TradingSymbol symbol : symbols.all()) {
                SymbolJournal journal = SymbolJournal.open(
                        config.directory(), symbol.id(), config.syncPolicy());
                engines.put(symbol.id(), new SymbolEngine(
                        symbol, projection, journal, config.snapshotEveryCommands(),
                        config.syncPolicy()));
            }
        } catch (RuntimeException e) {
            // 복구 중 실패했다. 이미 연 저널을 닫지 않으면 파일 핸들이 샌다.
            close();
            throw e;
        }
    }

    public SymbolEngine require(String symbolId) {
        SymbolEngine engine = engines.get(symbolId);
        if (engine == null) {
            throw new SymbolRegistry.UnknownSymbolException(symbolId);
        }
        return engine;
    }

    public Map<String, SymbolEngine> all() {
        return Map.copyOf(engines);
    }

    @Override
    public void close() {
        engines.values().forEach(SymbolEngine::close);
    }

    /** 프로세스 급사를 흉내 낸다. 큐에 남은 원장 반영 작업은 버려진다. */
    public void halt() {
        engines.values().forEach(SymbolEngine::halt);
    }
}
