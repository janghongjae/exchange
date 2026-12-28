package com.exchange.ledger.adapter;

import com.exchange.ledger.adapter.jdbc.JdbcLedgerRepository;
import com.exchange.ledger.application.LedgerService;
import com.exchange.ledger.application.ReconciliationService;
import com.exchange.ledger.testsupport.PostgresSupport;
import org.junit.jupiter.api.BeforeEach;

import javax.sql.DataSource;

/**
 * 원장 통합 테스트의 공통 기반. 컨테이너와 마이그레이션은 {@link PostgresSupport} 가 맡는다.
 */
public abstract class PostgresLedgerTest {

    protected static DataSource dataSource;

    protected JdbcLedgerRepository repository;
    protected LedgerService ledger;
    protected ReconciliationService reconciliation;

    @BeforeEach
    void resetLedger() {
        dataSource = PostgresSupport.dataSource();
        PostgresSupport.truncateAll();

        // 계정 id 캐시를 비우기 위해 테스트마다 새 인스턴스를 만든다.
        repository = new JdbcLedgerRepository(dataSource);
        ledger = new LedgerService(repository);
        reconciliation = new ReconciliationService(repository);
    }
}
