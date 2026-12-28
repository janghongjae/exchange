package com.exchange.api.web;

import com.exchange.trading.application.MarketDataService;
import com.exchange.trading.domain.SymbolRegistry;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 시세 WebSocket.
 *
 * <pre>
 *   클라이언트 → {"type":"subscribe","symbol":"KRW-BTC","levels":20}
 *   서버      → {"type":"snapshot","updateId":0,...}
 *   서버      → {"type":"update","updateId":1,...}
 *   서버      → {"type":"update","updateId":2,...}
 * </pre>
 *
 * 클라이언트는 {@code updateId} 의 연속성을 확인해야 한다.
 * 번호가 건너뛰면 갱신을 놓친 것이므로, 호가창을 버리고 다시 구독해 스냅샷부터 받아야 한다.
 */
@Component
public class MarketDataWebSocketHandler extends TextWebSocketHandler {

    /** 전송 버퍼 상한. 넘으면 그 세션을 끊는다. */
    private static final int SEND_BUFFER_BYTES = 512 * 1024;
    private static final int SEND_TIME_LIMIT_MILLIS = 5_000;
    private static final int DEFAULT_LEVELS = 20;

    private final MarketDataService marketData;
    private final ObjectMapper json;

    /** 세션 id → (구독한 심볼 집합, 구독자) */
    private final Map<String, SessionState> sessions = new ConcurrentHashMap<>();

    public MarketDataWebSocketHandler(MarketDataService marketData, ObjectMapper json) {
        this.marketData = marketData;
        this.json = json;
    }

    private record SessionState(WebSocketSubscriber subscriber, Set<String> symbols) {
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        // 느린 클라이언트가 전송 스레드를 붙잡지 못하게 버퍼 상한을 건다.
        WebSocketSession guarded = new ConcurrentWebSocketSessionDecorator(
                session, SEND_TIME_LIMIT_MILLIS, SEND_BUFFER_BYTES,
                ConcurrentWebSocketSessionDecorator.OverflowStrategy.TERMINATE);

        sessions.put(session.getId(), new SessionState(
                new WebSocketSubscriber(session.getId(), guarded, json), ConcurrentHashMap.newKeySet()));
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        SessionState state = sessions.get(session.getId());
        if (state == null) {
            return;
        }
        MarketDataMessages.ClientCommand command;
        try {
            command = json.readValue(message.getPayload(), MarketDataMessages.ClientCommand.class);
        } catch (Exception e) {
            state.subscriber().send(MarketDataMessages.ErrorMessage.of("BAD_REQUEST", "메시지를 읽을 수 없습니다"));
            return;
        }

        try {
            switch (command.type() == null ? "" : command.type()) {
                case "subscribe" -> subscribe(state, command);
                case "unsubscribe" -> unsubscribe(state, command.symbol());
                default -> state.subscriber().send(
                        MarketDataMessages.ErrorMessage.of("UNKNOWN_TYPE", "알 수 없는 요청입니다: " + command.type()));
            }
        } catch (SymbolRegistry.UnknownSymbolException e) {
            state.subscriber().send(MarketDataMessages.ErrorMessage.of("UNKNOWN_SYMBOL", e.getMessage()));
        }
    }

    private void subscribe(SessionState state, MarketDataMessages.ClientCommand command) {
        int levels = command.levels() == null ? DEFAULT_LEVELS : command.levels();
        marketData.subscribe(command.symbol(), state.subscriber(), levels);
        state.symbols().add(command.symbol());
    }

    private void unsubscribe(SessionState state, String symbol) {
        marketData.unsubscribe(symbol, state.subscriber().id());
        state.symbols().remove(symbol);
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        SessionState state = sessions.remove(session.getId());
        if (state == null) {
            return;
        }
        // 끊긴 세션이 피드에 남아 있으면 전송 실패가 계속 발생한다.
        state.symbols().forEach(symbol -> marketData.unsubscribe(symbol, state.subscriber().id()));
    }
}
