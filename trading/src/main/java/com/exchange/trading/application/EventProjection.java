package com.exchange.trading.application;

import com.exchange.engine.EngineEvent;
import com.exchange.trading.domain.TradingSymbol;

import java.time.Instant;
import java.util.List;

/** 엔진 이벤트를 바깥 세계(원장·주문 저장소)에 반영하는 쪽. */
@FunctionalInterface
public interface EventProjection {

    void project(TradingSymbol symbol, List<EngineEvent> events, Instant at);
}
