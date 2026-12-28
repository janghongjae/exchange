package com.exchange.trading;

import com.exchange.engine.OrderType;
import com.exchange.engine.Side;
import com.exchange.engine.Symbol;
import com.exchange.engine.TimeInForce;
import com.exchange.ledger.adapter.jdbc.JdbcLedgerRepository;
import com.exchange.ledger.application.LedgerService;
import com.exchange.ledger.application.ReconciliationService;
import com.exchange.ledger.domain.AccountKey;
import com.exchange.ledger.domain.Asset;
import com.exchange.ledger.domain.Assets;
import com.exchange.ledger.domain.EntryRef;
import com.exchange.ledger.domain.Money;
import com.exchange.ledger.testsupport.PostgresSupport;
import com.exchange.trading.adapter.jdbc.JdbcOrderRepository;
import com.exchange.trading.application.EngineRegistry;
import com.exchange.trading.application.LedgerProjector;
import com.exchange.trading.application.OrderResult;
import com.exchange.trading.application.PlaceOrderCommand;
import com.exchange.trading.application.TradingService;
import com.exchange.trading.domain.FeePolicy;
import com.exchange.trading.domain.SymbolRegistry;
import com.exchange.trading.domain.TradingSymbol;
import com.exchange.trading.port.OrderRecord;
import com.exchange.trading.port.OrderRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;

import javax.sql.DataSource;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/** 엔진 + 원장 + 주문 저장소를 실제로 엮어서 검증하는 통합 테스트의 기반. */
public abstract class TradingIntegrationTest {

    protected static final long ONE_BTC = 100_000_000L;
    protected static final TradingSymbol KRW_BTC = new TradingSymbol(
            Symbol.of("KRW-BTC", "BTC", "KRW", 0, 8),
            Assets.BTC, Assets.KRW, FeePolicy.DEFAULT);

    protected DataSource dataSource;
    protected JdbcLedgerRepository ledgerRepository;
    protected LedgerService ledger;
    protected ReconciliationService reconciliation;
    protected OrderRepository orders;
    protected EngineRegistry engines;
    protected TradingService trading;

    private final AtomicInteger clientOrderSequence = new AtomicInteger();

    @BeforeEach
    void setUpTrading() {
        dataSource = PostgresSupport.dataSource();
        PostgresSupport.truncateAll();

        ledgerRepository = new JdbcLedgerRepository(dataSource);
        ledger = new LedgerService(ledgerRepository);
        reconciliation = new ReconciliationService(ledgerRepository);
        orders = new JdbcOrderRepository(dataSource);

        SymbolRegistry symbols = new SymbolRegistry(List.of(KRW_BTC));
        engines = new EngineRegistry(symbols, new LedgerProjector(ledger, orders));
        trading = new TradingService(symbols, engines, orders, ledger,
                Clock.fixed(Instant.parse("2026-12-28T09:00:00Z"), ZoneOffset.UTC));
    }

    @AfterEach
    void tearDownTrading() {
        engines.close();
    }

    // --- 준비 ---

    protected void deposit(String user, Money amount) {
        ledger.deposit(user, amount, EntryRef.of("DEPOSIT", user + ":" + amount.asset().code()),
                Instant.parse("2026-12-28T08:00:00Z"));
    }

    protected Money krw(long amount) {
        return Money.of(Assets.KRW, amount);
    }

    protected Money btc(String amount) {
        return Money.of(Assets.BTC, amount);
    }

    // --- 주문 ---

    protected OrderResult buy(String user, long price, long quantity) {
        return buy(user, price, quantity, TimeInForce.GTC);
    }

    protected OrderResult buy(String user, long price, long quantity, TimeInForce tif) {
        return place(user, Side.BUY, price, quantity, tif, nextClientOrderId());
    }

    protected OrderResult sell(String user, long price, long quantity) {
        return sell(user, price, quantity, TimeInForce.GTC);
    }

    protected OrderResult sell(String user, long price, long quantity, TimeInForce tif) {
        return place(user, Side.SELL, price, quantity, tif, nextClientOrderId());
    }

    protected OrderResult place(String user, Side side, long price, long quantity,
                                TimeInForce tif, String clientOrderId) {
        return trading.place(new PlaceOrderCommand(clientOrderId, user, KRW_BTC.id(),
                side, OrderType.LIMIT, tif, price, quantity));
    }

    protected String nextClientOrderId() {
        return "c-" + clientOrderSequence.incrementAndGet();
    }

    // --- 잔고 조회 ---

    protected Money available(String user, Asset asset) {
        return ledgerRepository.balanceOf(AccountKey.userAvailable(user, asset));
    }

    protected Money locked(String user, Asset asset) {
        return ledgerRepository.balanceOf(AccountKey.userLocked(user, asset));
    }

    // --- 검증 ---

    protected void assertLedgerIsClean() {
        var report = reconciliation.verify();
        assertThat(report.isClean()).as(report.describe()).isTrue();
        assertThat(ledgerRepository.derivedAssetTotals().values()).allMatch(Money::isZero);
    }

    /**
     * 가장 중요한 검증: <b>잠긴 돈이 새지 않는다</b>.
     * <p>
     * 모든 주문이 끝난 뒤에는 어떤 사용자의 LOCKED 계정에도 잔액이 남아 있으면 안 된다.
     * 남아 있다면 체결·취소 경로 어딘가에서 잠금 해제를 빠뜨린 것이고,
     * 사용자 입장에서는 돈이 영원히 묶인 것이다.
     */
    protected void assertNoFundsStuckInLocked(String... users) {
        for (String user : users) {
            assertThat(locked(user, Assets.KRW))
                    .as("%s 의 KRW 가 잠긴 채 남아 있다", user)
                    .isEqualTo(Money.zero(Assets.KRW));
            assertThat(locked(user, Assets.BTC))
                    .as("%s 의 BTC 가 잠긴 채 남아 있다", user)
                    .isEqualTo(Money.zero(Assets.BTC));
        }
    }

    protected OrderRecord reload(long orderId) {
        return orders.find(orderId).orElseThrow();
    }
}
