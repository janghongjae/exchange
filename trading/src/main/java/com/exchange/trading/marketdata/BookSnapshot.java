package com.exchange.trading.marketdata;

import com.exchange.engine.BookDepth;

/**
 * 구독 시작 시 한 번 보내는 호가창 전체.
 *
 * @param updateId 이 스냅샷 직전까지 방송된 갱신 번호.
 *                 이어지는 갱신은 {@code updateId + 1} 부터 와야 한다.
 * @param sequence 이 스냅샷이 반영한 마지막 명령의 엔진 시퀀스. 진단용이다.
 */
public record BookSnapshot(String symbol, long updateId, long sequence, BookDepth depth) {
}
