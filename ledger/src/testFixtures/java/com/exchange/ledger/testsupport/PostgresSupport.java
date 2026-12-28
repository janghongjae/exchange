package com.exchange.ledger.testsupport;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.flywaydb.core.Flyway;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

/**
 * 통합 테스트용 PostgreSQL. 모든 모듈이 같은 컨테이너 하나를 공유한다.
 * <p>
 * 운영과 같은 DB 에서 검증한다. H2 를 쓰면 {@code NUMERIC(38,18)}, {@code ON CONFLICT},
 * {@code FOR UPDATE}, 트리거의 동작이 미묘하게 달라 정작 검증하려는 보장을 테스트하지 못한다.
 * <p>
 * 마이그레이션은 클래스패스 전체에서 찾는다. 모듈이 추가되면 그 모듈의 마이그레이션도 함께 적용된다.
 */
public final class PostgresSupport {

    private static final PostgreSQLContainer<?> CONTAINER =
            new PostgreSQLContainer<>(DockerImageName.parse("postgres:17-alpine"));

    private static volatile DataSource dataSource;

    private PostgresSupport() {
    }

    /** 컨테이너를 띄우고(최초 1회) 마이그레이션을 적용한 데이터소스를 돌려준다. */
    public static DataSource dataSource() {
        DataSource local = dataSource;
        if (local != null) {
            return local;
        }
        synchronized (PostgresSupport.class) {
            if (dataSource == null) {
                CONTAINER.start();

                HikariConfig config = new HikariConfig();
                // reWriteBatchedInserts: 배치 INSERT 를 하나의 다중 VALUES 문으로 재작성한다.
                // 운영 설정과 같게 맞춰야 측정값이 의미를 가진다.
                config.setJdbcUrl(CONTAINER.getJdbcUrl() + "?reWriteBatchedInserts=true");
                config.setUsername(CONTAINER.getUsername());
                config.setPassword(CONTAINER.getPassword());
                config.setMaximumPoolSize(32);
                HikariDataSource created = new HikariDataSource(config);

                Flyway.configure()
                        .dataSource(created)
                        .locations("classpath:db/migration")
                        .load()
                        .migrate();

                dataSource = created;
            }
            return dataSource;
        }
    }

    /**
     * 모든 업무 테이블을 비운다. 테이블 목록을 스키마에서 읽어 오므로
     * 마이그레이션이 추가되어도 이 코드를 고칠 일이 없다.
     * <p>
     * {@code TRUNCATE} 는 행 단위 DELETE 트리거를 거치지 않으므로 원장의 append-only 트리거에 막히지 않는다.
     */
    public static void truncateAll() {
        try (Connection connection = dataSource().getConnection();
             Statement statement = connection.createStatement()) {

            List<String> tables = new ArrayList<>();
            try (ResultSet rs = statement.executeQuery("""
                    SELECT tablename FROM pg_tables
                     WHERE schemaname = 'public' AND tablename <> 'flyway_schema_history'
                     ORDER BY tablename
                    """)) {
                while (rs.next()) {
                    tables.add(rs.getString(1));
                }
            }
            if (tables.isEmpty()) {
                return;
            }
            statement.execute("TRUNCATE " + String.join(", ", tables) + " RESTART IDENTITY CASCADE");
        } catch (SQLException e) {
            throw new IllegalStateException("테스트 DB 초기화에 실패했습니다", e);
        }
    }
}
