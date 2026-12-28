package com.exchange.ledger.adapter;

import com.exchange.ledger.adapter.jdbc.JdbcLedgerRepository;
import com.exchange.ledger.application.LedgerService;
import com.exchange.ledger.application.ReconciliationService;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * 원장 통합 테스트의 공통 기반.
 * <p>
 * 운영과 같은 PostgreSQL 에서 검증한다. H2 를 쓰면 {@code NUMERIC(38,18)},
 * {@code ON CONFLICT}, {@code FOR UPDATE}, 트리거 동작이 미묘하게 달라
 * 정작 검증하려는 정합성 보장을 테스트하지 못한다.
 * <p>
 * 컨테이너는 JVM 당 하나만 띄워 모든 테스트 클래스가 공유하고, 테스트마다 TRUNCATE 로 격리한다.
 */
public abstract class PostgresLedgerTest {

    private static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>(DockerImageName.parse("postgres:17-alpine"));

    static {
        POSTGRES.start();
    }

    protected static DataSource dataSource;

    protected JdbcLedgerRepository repository;
    protected LedgerService ledger;
    protected ReconciliationService reconciliation;

    @BeforeAll
    static void migrate() {
        if (dataSource == null) {
            HikariConfig config = new HikariConfig();
            config.setJdbcUrl(POSTGRES.getJdbcUrl());
            config.setUsername(POSTGRES.getUsername());
            config.setPassword(POSTGRES.getPassword());
            config.setMaximumPoolSize(32);
            dataSource = new HikariDataSource(config);

            Flyway.configure()
                    .dataSource(dataSource)
                    .locations("classpath:db/migration")
                    .load()
                    .migrate();
        }
    }

    @BeforeEach
    void resetLedger() throws SQLException {
        try (Connection connection = dataSource.getConnection();
             Statement statement = connection.createStatement()) {
            // TRUNCATE 는 행 단위 DELETE 트리거를 거치지 않으므로 append-only 트리거에 막히지 않는다.
            statement.execute("TRUNCATE journal_lines, journal_entries, balances, accounts RESTART IDENTITY CASCADE");
        }
        // 계정 id 캐시를 비우기 위해 테스트마다 새 인스턴스를 만든다.
        repository = new JdbcLedgerRepository(dataSource);
        ledger = new LedgerService(repository);
        reconciliation = new ReconciliationService(repository);
    }
}
