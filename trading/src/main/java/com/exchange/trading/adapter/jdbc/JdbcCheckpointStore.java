package com.exchange.trading.adapter.jdbc;

import com.exchange.trading.port.CheckpointStore;
import org.springframework.jdbc.core.simple.JdbcClient;

import javax.sql.DataSource;

/** PostgreSQL 체크포인트 저장소. */
public class JdbcCheckpointStore implements CheckpointStore {

    private final JdbcClient jdbc;

    public JdbcCheckpointStore(DataSource dataSource) {
        this.jdbc = JdbcClient.create(dataSource);
    }

    @Override
    public long projectedSequence(String symbolId) {
        return jdbc.sql("SELECT projected_sequence FROM projection_checkpoint WHERE symbol_id = ?")
                .param(symbolId)
                .query(Long.class)
                .optional()
                .orElse(0L);
    }

    @Override
    public void advance(String symbolId, long sequence) {
        jdbc.sql("""
                        INSERT INTO projection_checkpoint (symbol_id, projected_sequence)
                        VALUES (?, ?)
                        ON CONFLICT (symbol_id) DO UPDATE
                           SET projected_sequence = GREATEST(projection_checkpoint.projected_sequence,
                                                             EXCLUDED.projected_sequence),
                               updated_at = now()
                        """)
                .params(symbolId, sequence)
                .update();
    }
}
