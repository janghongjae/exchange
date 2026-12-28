package com.exchange.api;

import com.exchange.ledger.testsupport.PostgresSupport;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * API 계층 스모크 테스트. 컨트롤러부터 엔진·원장까지 실제로 한 번 관통시킨다.
 * <p>
 * 마이그레이션은 {@link PostgresSupport} 가 이미 적용하므로 Boot 의 Flyway 는 끈다.
 * <p>
 * 테스트마다 컨텍스트를 새로 띄운다({@code DirtiesContext}). 매칭 엔진의 호가창은 메모리에만 있어서
 * DB 만 비우면 둘의 상태가 어긋나기 때문이다. 이것은 테스트 편의가 아니라
 * <b>프로세스를 재시작하면 호가창이 사라진다</b>는 현재 구조의 한계를 그대로 비춘 것이다.
 * W4 에서 명령을 WAL 에 적고 재생하도록 바꾸면 이 제약이 사라진다.
 */
@SpringBootTest
@TestPropertySource(properties = {
        "spring.flyway.enabled=false",
        "exchange.journal.directory=${java.io.tmpdir}/exchange-api-test-journal"
})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class OrderApiTest {

    private static final String PRICE = "100000000";
    private static final String ONE_BTC = "100000000";

    @TestConfiguration
    static class TestDataSource {
        /**
         * destroyMethod 를 비워 두는 것이 중요하다. 컨텍스트가 닫힐 때 스프링이 이 커넥션 풀을
         * 닫아 버리면, 모든 테스트가 공유하는 풀이 두 번째 테스트부터 죽는다.
         * 풀의 수명은 {@link PostgresSupport} 가 관리한다.
         */
        @Bean(destroyMethod = "")
        @Primary
        DataSource dataSource() {
            return PostgresSupport.dataSource();
        }
    }

    @Autowired
    private WebApplicationContext context;

    private final ObjectMapper json = new ObjectMapper();
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        PostgresSupport.truncateAll();
        clearJournalDirectory();
        mvc = MockMvcBuilders.webAppContextSetup(context).build();
    }

    @Test
    @DisplayName("입금 → 주문 → 체결까지 API 로 관통한다")
    void endToEndTradeThroughApi() throws Exception {
        deposit("buyer", "KRW", "200000000", "d-buyer");
        deposit("seller", "BTC", "1", "d-seller");

        JsonNode sell = placeOrder("seller", "s-1", "SELL", PRICE, ONE_BTC);
        assertThat(sell.get("status").asText()).isEqualTo("OPEN");

        JsonNode buy = placeOrder("buyer", "b-1", "BUY", PRICE, ONE_BTC);
        assertThat(buy.get("status").asText()).isEqualTo("FILLED");
        assertThat(buy.get("filledQuantity").asLong()).isEqualTo(100_000_000L);

        // 매수자는 taker(10bp) 수수료를 떼고 0.999 BTC 를 받는다
        assertThat(balance("buyer", "BTC")).isEqualByComparingTo(new java.math.BigDecimal("0.99900000"));
        assertThat(balance("buyer", "KRW")).isEqualByComparingTo(new java.math.BigDecimal("100000000"));
        // 매도자는 maker(5bp) 수수료 5만원을 떼고 받는다
        assertThat(balance("seller", "KRW")).isEqualByComparingTo(new java.math.BigDecimal("99950000"));
    }

    @Test
    @DisplayName("같은 clientOrderId 로 다시 보내면 replay 로 응답한다")
    void duplicateRequestIsReplayed() throws Exception {
        deposit("alice", "KRW", "200000000", "d-alice");

        JsonNode first = placeOrder("alice", "same", "BUY", PRICE, ONE_BTC);
        JsonNode second = placeOrder("alice", "same", "BUY", PRICE, ONE_BTC);

        assertThat(first.get("replay").asBoolean()).isFalse();
        assertThat(second.get("replay").asBoolean()).isTrue();
        assertThat(second.get("orderId").asLong()).isEqualTo(first.get("orderId").asLong());
        assertThat(balance("alice", "KRW")).isEqualByComparingTo(new java.math.BigDecimal("100000000"));
    }

    @Test
    @DisplayName("주문을 취소하면 잠긴 자금이 돌아온다")
    void cancelReturnsLockedFunds() throws Exception {
        deposit("alice", "KRW", "200000000", "d-alice");
        JsonNode placed = placeOrder("alice", "c-1", "BUY", PRICE, ONE_BTC);

        String body = mvc.perform(delete("/api/orders/" + placed.get("orderId").asLong())
                        .header("X-User-Id", "alice"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertThat(json.readTree(body).get("status").asText()).isEqualTo("CANCELED");
        assertThat(balance("alice", "KRW")).isEqualByComparingTo(new java.math.BigDecimal("200000000"));
    }

    @Test
    @DisplayName("호가창을 조회할 수 있다")
    void depthIsVisible() throws Exception {
        deposit("alice", "KRW", "500000000", "d-alice");
        placeOrder("alice", "d-1", "BUY", "99000000", ONE_BTC);

        String body = mvc.perform(get("/api/market/KRW-BTC/depth").param("levels", "5"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        JsonNode depth = json.readTree(body);
        assertThat(depth.get("bids")).hasSize(1);
        assertThat(depth.get("bids").get(0).get("price").asLong()).isEqualTo(99_000_000L);
        assertThat(depth.get("asks")).isEmpty();
    }

    @Test
    @DisplayName("알 수 없는 심볼은 404 다")
    void unknownSymbolIsNotFound() throws Exception {
        mvc.perform(get("/api/market/KRW-DOGE/depth")).andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("시장가 주문은 아직 지원하지 않는다고 400 으로 알린다")
    void marketOrdersAreRejectedForNow() throws Exception {
        deposit("alice", "KRW", "200000000", "d-alice");

        String body = """
                {"clientOrderId":"m-1","symbol":"KRW-BTC","side":"BUY","type":"MARKET",
                 "timeInForce":"IOC","price":0,"quantity":%s}""".formatted(ONE_BTC);

        String response = mvc.perform(post("/api/orders")
                        .header("X-User-Id", "alice")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest())
                .andReturn().getResponse().getContentAsString();

        assertThat(json.readTree(response).get("error").asText()).isEqualTo("UNSUPPORTED_ORDER_TYPE");
    }

    // --- 헬퍼 ---

    /** 테스트마다 저널을 비운다. 비우지 않으면 이전 테스트의 호가창이 재생되어 살아난다. */
    private void clearJournalDirectory() {
        Path directory = Path.of(System.getProperty("java.io.tmpdir"), "exchange-api-test-journal");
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

    private JsonNode placeOrder(String user, String clientOrderId, String side,
                                String price, String quantity) throws Exception {
        String body = """
                {"clientOrderId":"%s","symbol":"KRW-BTC","side":"%s","type":"LIMIT",
                 "timeInForce":"GTC","price":%s,"quantity":%s}"""
                .formatted(clientOrderId, side, price, quantity);

        String response = mvc.perform(post("/api/orders")
                        .header("X-User-Id", user)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return json.readTree(response);
    }

    private void deposit(String user, String asset, String amount, String reference) throws Exception {
        String body = """
                {"asset":"%s","amount":%s,"reference":"%s"}""".formatted(asset, amount, reference);
        mvc.perform(post("/api/accounts/deposits")
                        .header("X-User-Id", user)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk());
    }

    private java.math.BigDecimal balance(String user, String asset) throws Exception {
        String response = mvc.perform(get("/api/accounts/balances").header("X-User-Id", user))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        for (JsonNode node : json.readTree(response)) {
            if (node.get("asset").asText().equals(asset)) {
                return node.get("available").decimalValue();
            }
        }
        throw new AssertionError("잔고에 자산이 없습니다: " + asset);
    }
}
