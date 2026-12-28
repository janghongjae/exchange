package com.exchange.trading.marketdata;

import com.exchange.engine.Side;

/**
 * 체결 한 건을 시세 구독자에게 알리는 형태.
 * <p>
 * 주문 id 나 사용자 id 는 담지 않는다. 시세는 공개 정보지만 누가 거래했는지는 아니다.
 *
 * @param takerSide 호가를 가져간 쪽. 매수세·매도세를 읽는 데 쓰인다.
 */
public record TradeTick(long tradeId, long price, long quantity, Side takerSide, long timestamp) {
}
