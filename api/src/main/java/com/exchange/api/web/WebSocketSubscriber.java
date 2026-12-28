package com.exchange.api.web;

import com.exchange.trading.marketdata.BookSnapshot;
import com.exchange.trading.marketdata.BookUpdate;
import com.exchange.trading.marketdata.MarketDataSubscriber;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import java.io.IOException;

/**
 * WebSocket 세션 하나를 시세 구독자로 감싼다.
 *
 * <h2>느린 구독자</h2>
 * 세션은 {@code ConcurrentWebSocketSessionDecorator} 로 감싸 들어온다.
 * 보내는 쪽이 따라오지 못해 버퍼가 차면 그 세션은 <b>끊긴다</b>.
 * 한 명의 느린 클라이언트 때문에 나머지 모두의 시세가 밀리는 것이 훨씬 나쁘기 때문이다.
 * <p>
 * 전송이 실패하면 예외를 그대로 올린다. 피드가 그 구독자를 떼어 낸다.
 */
public class WebSocketSubscriber implements MarketDataSubscriber {

    private final String id;
    private final WebSocketSession session;
    private final ObjectMapper json;

    public WebSocketSubscriber(String id, WebSocketSession session, ObjectMapper json) {
        this.id = id;
        this.session = session;
        this.json = json;
    }

    @Override
    public String id() {
        return id;
    }

    @Override
    public void onSnapshot(BookSnapshot snapshot) {
        send(MarketDataMessages.SnapshotMessage.of(snapshot));
    }

    @Override
    public void onUpdate(BookUpdate update) {
        send(MarketDataMessages.UpdateMessage.of(update));
    }

    @Override
    public void onDisconnect(String reason) {
        try {
            session.close();
        } catch (IOException ignored) {
            // 이미 닫힌 세션이다.
        }
    }

    public void send(Object payload) {
        try {
            session.sendMessage(new TextMessage(json.writeValueAsString(payload)));
        } catch (IOException | IllegalStateException e) {
            // 피드가 이 예외를 받고 구독을 끊는다.
            throw new IllegalStateException("시세 전송에 실패했습니다: " + id, e);
        }
    }
}
