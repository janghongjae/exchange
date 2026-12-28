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
import com.exchange.trading.application.MarketDataService;
import com.exchange.trading.application.TradingService;
import com.exchange.trading.domain.FeePolicy;
import com.exchange.trading.domain.SymbolRegistry;
import com.exchange.trading.domain.TradingSymbol;
import com.exchange.trading.adapter.jdbc.JdbcCheckpointStore;
import com.exchange.trading.application.JournalConfig;
import com.exchange.trading.port.CheckpointStore;
import com.exchange.trading.port.OrderRepository;
import com.exchange.wal.SyncPolicy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import javax.sql.DataSource;
import java.nio.file.Path;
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
    public CheckpointStore checkpointStore(DataSource dataSource) {
        return new JdbcCheckpointStore(dataSource);
    }

    @Bean
    public LedgerProjector ledgerProjector(LedgerService ledgerService, OrderRepository orderRepository,
                                           CheckpointStore checkpointStore, DataSource dataSource) {
        return new LedgerProjector(ledgerService, orderRepository, checkpointStore, dataSource);
    }

    @Bean
    public JournalConfig journalConfig(
            @Value("${exchange.journal.directory:./data/journal}") String directory,
            @Value("${exchange.journal.sync-policy:ALWAYS}") SyncPolicy syncPolicy,
            @Value("${exchange.journal.snapshot-every-commands:1000}") int snapshotEvery) {
        return new JournalConfig(Path.of(directory), syncPolicy, snapshotEvery);
    }

    /**
     * 심볼마다 엔진 스레드·투영 스레드·저널 파일이 하나씩 생긴다.
     * <p>
     * 이 빈을 만드는 동안 저널을 재생해 호가창을 복원한다. 기동이 끝나면
     * 죽기 직전의 상태가 그대로 서 있다.
     */
    @Bean(destroyMethod = "close")
    public EngineRegistry engineRegistry(SymbolRegistry symbols, LedgerProjector projector,
                                         JournalConfig journalConfig) {
        return new EngineRegistry(symbols, projector, journalConfig);
    }

    @Bean
    public TradingService tradingService(SymbolRegistry symbols, EngineRegistry engines,
                                         OrderRepository orders, LedgerService ledger, Clock clock) {
        return new TradingService(symbols, engines, orders, ledger, clock);
    }

    @Bean
    public MarketDataService marketDataService(SymbolRegistry symbols, EngineRegistry engines) {
        return new MarketDataService(symbols, engines);
    }

    @Bean
    public AccountService accountService(LedgerService ledger, SymbolRegistry symbols, Clock clock) {
        return new AccountService(ledger, symbols, clock);
    }
}
