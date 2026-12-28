package com.exchange.trading.adapter.jdbc;

import com.exchange.engine.OrderType;
import com.exchange.engine.Side;
import com.exchange.engine.TimeInForce;
import com.exchange.ledger.domain.Asset;
import com.exchange.ledger.domain.Assets;
import com.exchange.ledger.domain.Money;
import com.exchange.trading.domain.OrderRejectReason;
import com.exchange.trading.domain.OrderStatus;
import com.exchange.trading.port.NewOrder;
import com.exchange.trading.port.OrderRecord;
import com.exchange.trading.port.OrderRepository;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.List;
import java.util.Optional;

/** PostgreSQL 주문 저장소. */
public class JdbcOrderRepository implements OrderRepository {

    private static final String COLUMNS = """
            id, client_order_id, user_id, symbol_id, side, type, time_in_force,
            price, quantity, filled_quantity, locked_asset, locked_total, locked_used,
            status, reject_reason, sequence, created_at, updated_at
            """;

    private static final String SELECT = "SELECT " + COLUMNS + " FROM orders ";

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;

    public JdbcOrderRepository(DataSource dataSource) {
        this.jdbc = JdbcClient.create(dataSource);
        this.tx = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
    }

    @Override
    public InsertResult insertIfAbsent(NewOrder order) {
        return tx.execute(status -> {
            // RETURNING 으로 만들어진 행을 그대로 받는다. 다시 조회할 필요가 없다.
            Optional<OrderRecord> inserted = jdbc.sql("""
                            INSERT INTO orders (client_order_id, user_id, symbol_id, side, type,
                                                time_in_force, price, quantity,
                                                locked_asset, locked_total, status)
                            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'NEW')
                            ON CONFLICT (user_id, client_order_id) DO NOTHING
                            RETURNING
                        """ + COLUMNS)
                    .params(order.clientOrderId(), order.userId(), order.symbolId(),
                            order.side().name(), order.type().name(), order.timeInForce().name(),
                            order.price(), order.quantity(),
                            order.lockedTotal().asset().code(), order.lockedTotal().amount())
                    .query(MAPPER)
                    .optional();

            if (inserted.isPresent()) {
                return new InsertResult(inserted.get(), true);
            }
            OrderRecord existing = findByClientOrderId(order.userId(), order.clientOrderId())
                    .orElseThrow(() -> new IllegalStateException(
                            "client_order_id 충돌이 났지만 기존 주문을 찾을 수 없습니다: " + order.clientOrderId()));
            return new InsertResult(existing, false);
        });
    }

    @Override
    public Optional<OrderRecord> find(long orderId) {
        return jdbc.sql(SELECT + " WHERE id = ?").param(orderId).query(MAPPER).optional();
    }

    @Override
    public Optional<OrderRecord> findByClientOrderId(String userId, String clientOrderId) {
        return jdbc.sql(SELECT + " WHERE user_id = ? AND client_order_id = ?")
                .params(userId, clientOrderId)
                .query(MAPPER)
                .optional();
    }

    @Override
    public List<OrderRecord> findByUser(String userId, int limit) {
        return jdbc.sql(SELECT + " WHERE user_id = ? ORDER BY id DESC LIMIT ?")
                .params(userId, limit)
                .query(MAPPER)
                .list();
    }

    @Override
    public List<OrderRecord> findResting(String symbolId) {
        return jdbc.sql(SELECT + " WHERE symbol_id = ? AND status IN ('OPEN', 'PARTIALLY_FILLED') ORDER BY id")
                .param(symbolId)
                .query(MAPPER)
                .list();
    }

    @Override
    public void markOpen(long orderId, long sequence) {
        jdbc.sql("""
                        UPDATE orders SET status = 'OPEN', sequence = ?, updated_at = now()
                         WHERE id = ? AND status = 'NEW'
                        """)
                .params(sequence, orderId)
                .update();
    }

    @Override
    public Optional<OrderRecord> markRejected(long orderId, OrderRejectReason reason, Long sequence) {
        return jdbc.sql("""
                        UPDATE orders
                           SET status = 'REJECTED', reject_reason = ?, sequence = COALESCE(?, sequence),
                               updated_at = now()
                         WHERE id = ? AND status = 'NEW'
                        RETURNING
                        """ + COLUMNS)
                .params(reason.name(), sequence, orderId)
                .query(MAPPER)
                .optional();
    }

    @Override
    public OrderRecord applyFill(long orderId, long filledQuantity, Money lockedUsed) {
        return jdbc.sql("""
                        UPDATE orders
                           SET filled_quantity = filled_quantity + ?,
                               locked_used = locked_used + ?,
                               status = CASE WHEN filled_quantity + ? >= quantity
                                             THEN 'FILLED' ELSE 'PARTIALLY_FILLED' END,
                               updated_at = now()
                         WHERE id = ?
                        RETURNING
                        """ + COLUMNS)
                .params(filledQuantity, lockedUsed.amount(), filledQuantity, orderId)
                .query(MAPPER)
                .optional()
                .orElseThrow(() -> new IllegalStateException("체결을 반영할 주문이 없습니다: " + orderId));
    }

    @Override
    public Optional<OrderRecord> close(long orderId, OrderStatus status) {
        return jdbc.sql("""
                        UPDATE orders SET status = ?, updated_at = now()
                         WHERE id = ? AND status NOT IN ('FILLED', 'CANCELED', 'REJECTED')
                        RETURNING
                        """ + COLUMNS)
                .params(status.name(), orderId)
                .query(MAPPER)
                .optional();
    }

    private static final RowMapper<OrderRecord> MAPPER = JdbcOrderRepository::mapRow;

    private static OrderRecord mapRow(ResultSet rs, int rowNum) throws SQLException {
        Asset lockedAsset = Assets.of(rs.getString("locked_asset"));
        String rejectReason = rs.getString("reject_reason");
        // wasNull() 은 "직전에 읽은 컬럼"을 가리킨다. 반드시 읽은 직후에 확인해야 한다.
        long sequenceValue = rs.getLong("sequence");
        Long sequence = rs.wasNull() ? null : sequenceValue;

        return new OrderRecord(
                rs.getLong("id"),
                rs.getString("client_order_id"),
                rs.getString("user_id"),
                rs.getString("symbol_id"),
                Side.valueOf(rs.getString("side")),
                OrderType.valueOf(rs.getString("type")),
                TimeInForce.valueOf(rs.getString("time_in_force")),
                rs.getLong("price"),
                rs.getLong("quantity"),
                rs.getLong("filled_quantity"),
                new Money(lockedAsset, rs.getBigDecimal("locked_total")),
                new Money(lockedAsset, rs.getBigDecimal("locked_used")),
                OrderStatus.valueOf(rs.getString("status")),
                rejectReason == null ? null : OrderRejectReason.valueOf(rejectReason),
                sequence,
                toInstant(rs.getTimestamp("created_at")),
                toInstant(rs.getTimestamp("updated_at")));
    }

    private static java.time.Instant toInstant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }
}
