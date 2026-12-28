package com.exchange.trading.marketdata;

/**
 * 시세를 받는 쪽. WebSocket 세션 하나가 보통 하나다.
 * <p>
 * <b>모든 메서드는 빠르게 돌아와야 한다.</b> 피드는 단일 스레드로 모든 구독자에게 전달하므로,
 * 한 구독자가 여기서 블로킹하면 나머지 전체가 멈춘다.
 * 네트워크 전송처럼 느린 작업은 구독자 쪽에서 버퍼에 넣고 즉시 돌아와야 한다.
 * <p>
 * 여기서 예외를 던지면 피드가 그 구독자를 끊는다. 깨진 구독자 하나가 피드를 멈추게 둘 수는 없다.
 */
public interface MarketDataSubscriber {

    String id();

    void onSnapshot(BookSnapshot snapshot);

    void onUpdate(BookUpdate update);

    /** 피드가 이 구독을 끊었다. 재구독하려면 스냅샷부터 다시 받아야 한다. */
    void onDisconnect(String reason);
}
