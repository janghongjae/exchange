package com.exchange.trading.application;

import com.exchange.engine.Command;
import com.exchange.engine.EngineEvent;
import com.exchange.trading.domain.TradingSymbol;

import java.util.List;

/**
 * 엔진 이벤트를 바깥 세계(원장·주문 저장소)에 반영하는 쪽.
 * <p>
 * 명령을 함께 받는다. 반영 시각은 명령의 타임스탬프에서 끌어내야 하고
 * (그래야 재생이 같은 분개를 만든다), 체크포인트는 명령의 시퀀스로 전진한다.
 */
@FunctionalInterface
public interface EventProjection {

    void project(TradingSymbol symbol, Command command, List<EngineEvent> events);
}
