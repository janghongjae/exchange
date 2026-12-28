package com.exchange.api.config;

import com.exchange.engine.Symbol;
import com.exchange.ledger.adapter.jdbc.JdbcLedgerRepository;
import com.exchange.ledger.application.LedgerService;
import com.exchange.ledger.application.ReconciliationService;
import com.exchange.ledger.domain.Assets;
import com.exchange.ledger.port.LedgerRepository;
import com.exchange.trading.adapter.jdbc.JdbcOrderRepository;
import com.exchange.trading.application.AccountService;
import com.exchange.trading.application.EngineRegistry;
import com.exchange.trading.application.LedgerProjector;
import com.exchange.trading.application.TradingService;
import com.exchange.trading.domain.FeePolicy;
import com.exchange.trading.domain.SymbolRegistry;
import com.exchange.trading.domain.TradingSymbol;
import com.exchange.trading.port.OrderRepository;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import javax.sql.DataSource;
import java.time.Clock;
import java.util.List;

/**
 * 조립. 도메인 클래스에는 스프링 애너테이션이 하나도 없고, 연결만 여기서 한다.
 * <p>
 * 덕분에 engine·ledger·trading 모듈의 테스트는 스프링 컨텍스트 없이 돌아간다.
 */
@Configuration
public class TradingConfiguration {

    @Bean
    public Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    public SymbolRegistry symbolRegistry() {
        return new SymbolRegistry(List.of(
                new TradingSymbol(Symbol.of("KRW-BTC", "BTC", "KRW", 0, 8),
                        Assets.BTC, Assets.KRW, FeePolicy.DEFAULT),
                // ETH 는 소수점 18자리라 price × quantity 가 long 을 넘긴다.
                // 체결대금 계산이 터지므로 현재 스케일로는 상장할 수 없다. 자산 스케일 정리 후 추가한다.
                new TradingSymbol(Symbol.of("KRW-USDT", "USDT", "KRW", 0, 6),
                        Assets.USDT, Assets.KRW, FeePolicy.DEFAULT)));
    }

    @Bean
    public LedgerRepository ledgerRepository(DataSource dataSource) {
        return new JdbcLedgerRepository(dataSource);
    }

    @Bean
    public LedgerService ledgerService(LedgerRepository ledgerRepository) {
        return new LedgerService(ledgerRepository);
    }

    @Bean
    public ReconciliationService reconciliationService(LedgerRepository ledgerRepository) {
        return new ReconciliationService(ledgerRepository);
    }

    @Bean
    public OrderRepository orderRepository(DataSource dataSource) {
        return new JdbcOrderRepository(dataSource);
    }

    @Bean
    public LedgerProjector ledgerProjector(LedgerService ledgerService, OrderRepository orderRepository) {
        return new LedgerProjector(ledgerService, orderRepository);
    }

    /** 심볼마다 엔진 스레드와 투영 스레드가 하나씩 뜬다. 종료 시 함께 닫힌다. */
    @Bean(destroyMethod = "close")
    public EngineRegistry engineRegistry(SymbolRegistry symbols, LedgerProjector projector) {
        return new EngineRegistry(symbols, projector);
    }

    @Bean
    public TradingService tradingService(SymbolRegistry symbols, EngineRegistry engines,
                                         OrderRepository orders, LedgerService ledger, Clock clock) {
        return new TradingService(symbols, engines, orders, ledger, clock);
    }

    @Bean
    public AccountService accountService(LedgerService ledger, SymbolRegistry symbols, Clock clock) {
        return new AccountService(ledger, symbols, clock);
    }
}
