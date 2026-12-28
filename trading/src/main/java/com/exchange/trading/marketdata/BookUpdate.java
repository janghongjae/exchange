package com.exchange.trading.marketdata;

import com.exchange.engine.BookChange;

import java.util.List;

/**
 * 명령 하나가 만든 시세 변화.
 *
 * @param updateId 방송된 갱신마다 1씩 증가하는 번호. <b>구독자는 이것으로 유실을 감지한다.</b>
 *                 엔진 시퀀스는 쓸 수 없다 — 호가를 바꾸지 않은 명령은 방송되지 않아
 *                 시퀀스에 구멍이 생기고, 그것을 유실과 구별할 수 없기 때문이다.
 * @param sequence 이 갱신을 만든 명령의 엔진 시퀀스. 진단용이다.
 */
public record BookUpdate(String symbol, long updateId, long sequence,
                         List<BookChange> changes, List<TradeTick> trades) {

    public BookUpdate {
        changes = List.copyOf(changes);
        trades = List.copyOf(trades);
    }

    public boolean isEmpty() {
        return changes.isEmpty() && trades.isEmpty();
    }
}
