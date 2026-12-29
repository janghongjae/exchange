package com.exchange.trading.application;

import com.exchange.trading.domain.TradingSymbol;

import java.util.List;

/**
 * 엔진 이벤트를 바깥 세계(원장·주문 저장소)에 반영하는 쪽.
 * <p>
 * <b>묶음으로 받는다.</b> 명령 하나마다 트랜잭션을 열고 잠금을 잡고 체크포인트를 올리면
 * 그 고정 비용이 명령 수만큼 든다. 묶으면 그 비용을 묶음 전체가 한 번만 치른다.
 * <p>
 * 묶음 안의 명령은 반드시 <b>시퀀스 순서</b>로 들어온다.
 * 체결보다 취소가 먼저 반영되면 아직 정산되지 않은 자금까지 풀리기 때문이다(ADR-0006).
 */
@FunctionalInterface
public interface EventProjection {

    void project(TradingSymbol symbol, List<ProjectedCommand> batch);
}
