package com.exchange.api;

import com.exchange.ledger.testsupport.PostgresSupport;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import javax.sql.DataSource;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 시세 WebSocket 을 실제 서버에 붙어서 검증한다.
 * <p>
 * 확인하는 것은 하나다 — <b>클라이언트가 스냅샷 + 갱신만 받아 거래소와 같은 호가창을 그릴 수 있는가.</b>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestPropertySource(properties = {
        "spring.flyway.enabled=false",
        "exchange.journal.directory=${java.io.tmpdir}/exchange-ws-test-journal"
})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class MarketDataWebSocketTest {

    private static final String SYMBOL = "KRW-BTC";
    private static final long ONE_BTC = 100_000_000L;

    @TestConfiguration
    static class TestDataSource {
        @Bean(destroyMethod = "")
        @Primary
        DataSource dataSource() {
            return PostgresSupport.dataSource();
        }
    }

    @LocalServerPort
    private int port;

    @Autowired
    private TestRestTemplate rest;

    private final ObjectMapper json = new ObjectMapper();

    @BeforeEach
    void setUp() {
        PostgresSupport.truncateAll();
        clearJournalDirectory();
    }

    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    @DisplayName("구독하면 스냅샷을 받고, 이후 주문이 갱신으로 흘러온다")
    void snapshotThenUpdates() throws Exception {
        deposit("seller", "BTC", "2", "d1");
        deposit("buyer", "KRW", "500000000", "d2");

        // 구독 전에 쌓인 호가는 스냅샷에 담겨야 한다
        placeOrder("seller", "s1", "SELL", 101_000_000L, ONE_BTC);

        try (CollectingClient client = connect()) {
            client.send("""
                    {"type":"subscribe","symbol":"%s","levels":10}""".formatted(SYMBOL));

            JsonNode snapshot = client.awaitMessage("snapshot");
            assertThat(snapshot.get("symbol").asText()).isEqualTo(SYMBOL);
            assertThat(snapshot.get("asks")).hasSize(1);
            assertThat(snapshot.get("asks").get(0).get("price").asLong()).isEqualTo(101_000_000L);
            assertThat(snapshot.get("bids")).isEmpty();

            long updateId = snapshot.get("updateId").asLong();

            // 구독 이후의 변화는 갱신으로 온다
            placeOrder("buyer", "b1", "BUY", 99_000_000L, ONE_BTC);
            JsonNode update = client.awaitMessage("update");

            assertThat(update.get("updateId").asLong())
                    .as("스냅샷 다음 갱신 번호가 이어져야 한다")
                    .isEqualTo(updateId + 1);
            assertThat(update.get("changes")).hasSize(1);
            assertThat(update.get("changes").get(0).get("side").asText()).isEqualTo("BUY");
            assertThat(update.get("changes").get(0).get("quantity").asLong()).isEqualTo(ONE_BTC);
        }
    }

    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    @DisplayName("체결이 일어나면 호가 변화와 체결 내역이 함께 온다")
    void tradesArrive() throws Exception {
        deposit("seller", "BTC", "1", "d1");
        deposit("buyer", "KRW", "200000000", "d2");
        placeOrder("seller", "s1", "SELL", 100_000_000L, ONE_BTC);

        try (CollectingClient client = connect()) {
            client.send("""
                    {"type":"subscribe","symbol":"%s"}""".formatted(SYMBOL));
            client.awaitMessage("snapshot");

            placeOrder("buyer", "b1", "BUY", 100_000_000L, ONE_BTC);
            JsonNode update = client.awaitMessage("update");

            assertThat(update.get("trades")).hasSize(1);
            assertThat(update.get("trades").get(0).get("price").asLong()).isEqualTo(100_000_000L);
            assertThat(update.get("trades").get(0).get("takerSide").asText()).isEqualTo("BUY");
            // 매도 호가가 사라진 것도 함께 온다
            assertThat(update.get("changes").get(0).get("quantity").asLong()).isZero();
        }
    }

    @Test
    @Timeout(value = 90, unit = TimeUnit.SECONDS)
    @DisplayName("스냅샷 + 갱신만으로 그린 호가창이 REST 조회 결과와 일치한다")
    void clientSideBookMatchesServer() throws Exception {
        deposit("seller", "BTC", "5", "d1");
        deposit("buyer", "KRW", "2000000000", "d2");

        try (CollectingClient client = connect()) {
            client.send("""
                    {"type":"subscribe","symbol":"%s","levels":50}""".formatted(SYMBOL));
            JsonNode snapshot = client.awaitMessage("snapshot");

            Map<Long, Long> bids = new TreeMap<>(Comparator.reverseOrder());
            Map<Long, Long> asks = new TreeMap<>();
            long expectedUpdateId = snapshot.get("updateId").asLong() + 1;

            int orders = 12;
            for (int i = 0; i < orders; i++) {
                if (i % 2 == 0) {
                    placeOrder("seller", "s" + i, "SELL", 101_000_000L + i * 100_000L, ONE_BTC / 10);
                } else {
                    placeOrder("buyer", "b" + i, "BUY", 99_000_000L - i * 100_000L, ONE_BTC / 10);
                }
            }

            for (int i = 0; i < orders; i++) {
                JsonNode update = client.awaitMessage("update");
                assertThat(update.get("updateId").asLong())
                        .as("갱신 번호에 구멍이 생겼다")
                        .isEqualTo(expectedUpdateId++);
                for (JsonNode change : update.get("changes")) {
                    Map<Long, Long> side = change.get("side").asText().equals("BUY") ? bids : asks;
                    long price = change.get("price").asLong();
                    long quantity = change.get("quantity").asLong();
                    if (quantity == 0) {
                        side.remove(price);
                    } else {
                        side.put(price, quantity);
                    }
                }
            }

            JsonNode depth = json.readTree(rest.getForObject(
                    "/api/market/" + SYMBOL + "/depth?levels=50", String.class));

            assertThat(lines(bids)).isEqualTo(restLines(depth.get("bids")));
            assertThat(lines(asks)).isEqualTo(restLines(depth.get("asks")));
            assertThat(asks).as("호가창이 비어 있으면 검증이 공허하다").isNotEmpty();
        }
    }

    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    @DisplayName("없는 심볼을 구독하면 오류를 돌려준다")
    void unknownSymbolReturnsError() throws Exception {
        try (CollectingClient client = connect()) {
            client.send("""
                    {"type":"subscribe","symbol":"KRW-DOGE"}""");

            JsonNode error = client.awaitMessage("error");
            assertThat(error.get("error").asText()).isEqualTo("UNKNOWN_SYMBOL");
        }
    }

    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    @DisplayName("구독을 끊으면 더 이상 갱신이 오지 않는다")
    void unsubscribeStopsUpdates() throws Exception {
        deposit("buyer", "KRW", "500000000", "d1");

        try (CollectingClient client = connect()) {
            client.send("""
                    {"type":"subscribe","symbol":"%s"}""".formatted(SYMBOL));
            client.awaitMessage("snapshot");

            placeOrder("buyer", "b1", "BUY", 99_000_000L, ONE_BTC);
            client.awaitMessage("update");

            client.send("""
                    {"type":"unsubscribe","symbol":"%s"}""".formatted(SYMBOL));
            // 해지가 피드 큐에서 처리될 때까지 여유를 준다
            TimeUnit.MILLISECONDS.sleep(300);

            placeOrder("buyer", "b2", "BUY", 98_000_000L, ONE_BTC);

            assertThat(client.poll(1, TimeUnit.SECONDS))
                    .as("구독을 끊었는데 갱신이 계속 온다")
                    .isNull();
        }
    }

    // --- 도구 ---

    private CollectingClient connect() throws Exception {
        CollectingClient client = new CollectingClient(json);
        WebSocketSession session = new StandardWebSocketClient()
                .execute(client, null, URI.create("ws://localhost:" + port + "/ws/market"))
                .get(10, TimeUnit.SECONDS);
        client.bind(session);
        return client;
    }

    /** 받은 메시지를 큐에 쌓는 테스트 클라이언트. */
    private static final class CollectingClient extends TextWebSocketHandler implements AutoCloseable {

        private final BlockingQueue<JsonNode> messages = new LinkedBlockingQueue<>();
        private final ObjectMapper json;
        private volatile WebSocketSession session;

        CollectingClient(ObjectMapper json) {
            this.json = json;
        }

        void bind(WebSocketSession session) {
            this.session = session;
        }

        @Override
        protected void handleTextMessage(WebSocketSession session, TextMessage message) throws Exception {
            messages.add(json.readTree(message.getPayload()));
        }

        @Override
        public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
            // 테스트가 끝나며 닫히는 것이 정상이다.
        }

        void send(String payload) throws IOException {
            session.sendMessage(new TextMessage(payload));
        }

        JsonNode poll(long timeout, TimeUnit unit) throws InterruptedException {
            return messages.poll(timeout, unit);
        }

        /** 해당 타입의 메시지가 올 때까지 기다린다. */
        JsonNode awaitMessage(String type) throws InterruptedException {
            List<String> seen = new ArrayList<>();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
            while (System.nanoTime() < deadline) {
                JsonNode message = messages.poll(1, TimeUnit.SECONDS);
                if (message == null) {
                    continue;
                }
                String actual = message.path("type").asText();
                if (actual.equals(type)) {
                    return message;
                }
                seen.add(actual);
            }
            throw new AssertionError("'%s' 메시지를 받지 못했습니다. 받은 것: %s".formatted(type, seen));
        }

        @Override
        public void close() throws IOException {
            if (session != null && session.isOpen()) {
                session.close();
            }
        }
    }

    private void placeOrder(String user, String clientOrderId, String side, long price, long quantity) {
        String body = """
                {"clientOrderId":"%s","symbol":"%s","side":"%s","type":"LIMIT",
                 "timeInForce":"GTC","price":%d,"quantity":%d}"""
                .formatted(clientOrderId, SYMBOL, side, price, quantity);
        rest.postForEntity("/api/orders", jsonEntity(user, body), String.class);
    }

    private void deposit(String user, String asset, String amount, String reference) {
        String body = """
                {"asset":"%s","amount":%s,"reference":"%s"}""".formatted(asset, amount, reference);
        rest.postForEntity("/api/accounts/deposits", jsonEntity(user, body), String.class);
    }

    private HttpEntity<String> jsonEntity(String user, String body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("X-User-Id", user);
        return new HttpEntity<>(body, headers);
    }

    private List<String> lines(Map<Long, Long> side) {
        return side.entrySet().stream().map(e -> e.getKey() + ":" + e.getValue()).toList();
    }

    private List<String> restLines(JsonNode levels) {
        List<String> out = new ArrayList<>();
        levels.forEach(level -> out.add(level.get("price").asLong() + ":" + level.get("quantity").asLong()));
        return out;
    }

    private void clearJournalDirectory() {
        Path directory = Path.of(System.getProperty("java.io.tmpdir"), "exchange-ws-test-journal");
        if (!Files.isDirectory(directory)) {
            return;
        }
        try (var entries = Files.list(directory)) {
            for (Path path : entries.toList()) {
                Files.deleteIfExists(path);
            }
        } catch (IOException e) {
            throw new IllegalStateException("저널 디렉터리를 비우지 못했습니다", e);
        }
    }
}
