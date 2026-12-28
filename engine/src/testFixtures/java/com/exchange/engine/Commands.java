package com.exchange.engine;

/**
 * 테스트용 명령 생성기.
 * <p>
 * 시퀀스와 주문 id 를 대신 매겨 준다. 엔진이 이 값들을 스스로 만들지 않기 때문에
 * (그래야 결정론이 성립한다) 테스트도 바깥에서 넣어 줘야 한다.
 */
public final class Commands {

    public static final Symbol KRW_BTC = Symbol.of("KRW-BTC", "BTC", "KRW", 0, 8);

    /** 0.00000001 BTC = 1 사토시. 수량은 사토시 단위 정수다. */
    public static final long SATOSHI = 1L;
    public static final long ONE_BTC = 100_000_000L;

    private long sequence;
    private long orderId;
    private long timestamp = 1_700_000_000_000_000L;

    public Command.PlaceOrder limit(String user, Side side, long price, long quantity) {
        return limit(user, side, price, quantity, TimeInForce.GTC);
    }

    public Command.PlaceOrder limit(String user, Side side, long price, long quantity, TimeInForce tif) {
        return place(user, side, OrderType.LIMIT, tif, price, quantity);
    }

    public Command.PlaceOrder market(String user, Side side, long quantity) {
        return place(user, side, OrderType.MARKET, TimeInForce.IOC, 0, quantity);
    }

    public Command.PlaceOrder place(String user, Side side, OrderType type, TimeInForce tif,
                             long price, long quantity) {
        return new Command.PlaceOrder(++sequence, timestamp++, ++orderId,
                "c-" + orderId, user, side, type, tif, price, quantity);
    }

    public Command.CancelOrder cancel(String user, long targetOrderId) {
        return new Command.CancelOrder(++sequence, timestamp++, targetOrderId, user);
    }

    /** 직전에 만든 주문의 id. */
    public long lastOrderId() {
        return orderId;
    }
}
