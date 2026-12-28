package com.exchange.ledger.adapter.jdbc;

import com.exchange.ledger.domain.AccountKey;
import com.exchange.ledger.domain.AccountPurpose;
import com.exchange.ledger.domain.Asset;
import com.exchange.ledger.domain.Assets;
import com.exchange.ledger.domain.Direction;
import com.exchange.ledger.domain.EntryRef;
import com.exchange.ledger.domain.EventType;
import com.exchange.ledger.domain.InsufficientFundsException;
import com.exchange.ledger.domain.JournalEntry;
import com.exchange.ledger.domain.JournalLine;
import com.exchange.ledger.domain.LedgerException;
import com.exchange.ledger.domain.Money;
import com.exchange.ledger.domain.OwnerType;
import com.exchange.ledger.port.BalanceSnapshot;
import com.exchange.ledger.port.LedgerRepository;
import com.exchange.ledger.port.PostedEntry;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * PostgreSQL 원장 어댑터.
 * <p>
 * JPA 대신 명시적 SQL 을 쓴다. 원장은 쿼리 한 줄, 잠금 하나가 정합성에 직결되므로
 * ORM 이 무엇을 언제 날리는지 추측해야 하는 상황을 만들지 않는다.
 * <p>
 * 동시성 전략
 * <ul>
 *   <li>분개 헤더를 {@code ON CONFLICT DO NOTHING} 으로 먼저 넣어 멱등성을 DB 유니크 제약에 위임한다.</li>
 *   <li>관여하는 잔고 행을 <b>account_id 오름차순</b>으로 {@code FOR UPDATE} 잠근다.
 *       잠금 순서를 전역으로 고정해 교착(deadlock)을 구조적으로 제거한다.</li>
 *   <li>잠근 뒤 잔고를 읽어 음수 여부를 먼저 판정하고, DB CHECK 제약은 최종 방어선으로 남긴다.</li>
 * </ul>
 */
public class JdbcLedgerRepository implements LedgerRepository {

    private static final String USER_NON_NEGATIVE_CONSTRAINT = "balances_user_non_negative_ck";

    private final JdbcClient jdbc;
    /** 배치 전송용. JdbcClient 에는 배치 API 가 없다. */
    private final JdbcTemplate batchJdbc;
    private final TransactionTemplate tx;
    private final Map<AccountKey, Long> accountIdCache = new ConcurrentHashMap<>();

    public JdbcLedgerRepository(DataSource dataSource) {
        this.jdbc = JdbcClient.create(dataSource);
        this.batchJdbc = new JdbcTemplate(dataSource);
        this.tx = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
    }

    @Override
    public long ensureAccount(AccountKey key) {
        Long cached = accountIdCache.get(key);
        if (cached != null) {
            return cached;
        }
        long id = tx.execute(status -> insertAccountIfAbsent(key));
        accountIdCache.put(key, id);
        return id;
    }

    private long insertAccountIfAbsent(AccountKey key) {
        Optional<Long> inserted = jdbc.sql("""
                        INSERT INTO accounts (owner_type, owner_id, asset, purpose)
                        VALUES (?, ?, ?, ?)
                        ON CONFLICT (owner_type, owner_id, asset, purpose) DO NOTHING
                        RETURNING id
                        """)
                .params(key.ownerType().name(), key.ownerId(), key.asset().code(), key.purpose().name())
                .query(Long.class)
                .optional();

        long id = inserted.orElseGet(() -> jdbc.sql("""
                        SELECT id FROM accounts
                        WHERE owner_type = ? AND owner_id = ? AND asset = ? AND purpose = ?
                        """)
                .params(key.ownerType().name(), key.ownerId(), key.asset().code(), key.purpose().name())
                .query(Long.class)
                .single());

        jdbc.sql("""
                        INSERT INTO balances (account_id, owner_type, asset)
                        VALUES (?, ?, ?)
                        ON CONFLICT (account_id) DO NOTHING
                        """)
                .params(id, key.ownerType().name(), key.asset().code())
                .update();

        return id;
    }

    @Override
    public List<Long> ensureAccounts(Collection<AccountKey> keys) {
        List<Long> ids = new ArrayList<>(keys.size());
        for (AccountKey key : keys) {
            ids.add(ensureAccount(key));
        }
        ids.sort(Comparator.naturalOrder());
        return ids;
    }

    @Override
    public void lockBalances(List<Long> accountIdsAscending) {
        lockAndRead(accountIdsAscending);
    }

    /**
     * 잔고 행들을 <b>한 번의 질의로</b> 잠그고 현재 값을 읽는다.
     * <p>
     * 계정마다 따로 잠그면 계정 수만큼 DB 를 왕복한다. 측정해 보니 주문 하나에 9.2회였다.
     * {@code IN} 으로 묶으면 1회가 된다.
     * <p>
     * {@code ORDER BY account_id} 가 잠금 순서를 정한다. 이 순서가 전역으로 같아야
     * 교착이 생기지 않는다(ADR-0008). 모든 트랜잭션이 이 함수 하나를 거치므로 순서가 어긋날 수 없다.
     */
    private Map<Long, BigDecimal> lockAndRead(List<Long> accountIds) {
        if (accountIds.isEmpty()) {
            return Map.of();
        }
        String placeholders = String.join(", ", Collections.nCopies(accountIds.size(), "?"));
        List<Object[]> rows = jdbc.sql("""
                        SELECT account_id, balance FROM balances
                         WHERE account_id IN (%s)
                         ORDER BY account_id
                           FOR UPDATE
                        """.formatted(placeholders))
                .params(accountIds.stream().map(Object.class::cast).toList())
                .query((rs, rowNum) -> new Object[] { rs.getLong("account_id"), rs.getBigDecimal("balance") })
                .list();

        Map<Long, BigDecimal> balances = new LinkedHashMap<>(rows.size());
        for (Object[] row : rows) {
            balances.put((Long) row[0], (BigDecimal) row[1]);
        }
        if (balances.size() != accountIds.size()) {
            throw new LedgerException("잠글 잔고 행이 없습니다: 요청 %d개, 조회 %d개"
                    .formatted(accountIds.size(), balances.size()));
        }
        return balances;
    }

    @Override
    public PostedEntry append(JournalEntry entry) {
        // 계정 생성은 본 트랜잭션 밖에서 먼저 끝낸다.
        // 본 트랜잭션이 롤백될 때 존재하지 않는 계정 id 가 캐시에 남는 것을 막기 위해서다.
        Map<AccountKey, Long> accountIds = new LinkedHashMap<>();
        for (JournalLine line : entry.lines()) {
            accountIds.computeIfAbsent(line.account(), this::ensureAccount);
        }

        return tx.execute(status -> {
            Optional<InsertedHeader> entryId = insertHeader(entry);
            if (entryId.isEmpty()) {
                // 같은 ref 가 이미 기록되어 있다. 원장은 움직이지 않는다.
                return findByRef(entry.ref())
                        .orElseThrow(() -> new LedgerException("ref 충돌이 났지만 기존 분개를 찾을 수 없습니다: " + entry.ref()))
                        .asReplay();
            }
            InsertedHeader header = entryId.get();
            long id = header.id();

            Map<Long, Money> deltas = aggregateDeltas(entry, accountIds);

            lockAndValidate(accountIds, deltas);
            insertLines(id, entry, accountIds);
            applyDeltas(deltas);

            return new PostedEntry(id, entry.ref(), entry.eventType(), entry.occurredAt(),
                    header.recordedAt(), entry.lines(), false);
        });
    }

    private record InsertedHeader(long id, Instant recordedAt) {
    }

    /**
     * 분개 헤더를 넣고 id 와 기록 시각을 함께 받아 온다.
     * <p>
     * {@code RETURNING} 으로 두 값을 같이 받으면 기록 시각을 다시 조회할 필요가 없다. 왕복 한 번이 준다.
     */
    private Optional<InsertedHeader> insertHeader(JournalEntry entry) {
        return jdbc.sql("""
                        INSERT INTO journal_entries (event_type, ref_type, ref_id, occurred_at)
                        VALUES (?, ?, ?, ?)
                        ON CONFLICT (ref_type, ref_id) DO NOTHING
                        RETURNING id, recorded_at
                        """)
                .params(entry.eventType().name(), entry.ref().type(), entry.ref().id(),
                        Timestamp.from(entry.occurredAt()))
                .query((rs, rowNum) -> new InsertedHeader(
                        rs.getLong("id"), rs.getTimestamp("recorded_at").toInstant()))
                .optional();
    }

    /** 계정별 순증감. 한 분개 안에서 같은 계정이 여러 번 나와도 하나로 합친다. */
    private Map<Long, Money> aggregateDeltas(JournalEntry entry, Map<AccountKey, Long> accountIds) {
        Map<Long, Money> deltas = new LinkedHashMap<>();
        for (JournalLine line : entry.lines()) {
            long accountId = accountIds.get(line.account());
            deltas.merge(accountId, line.signedAmount(), Money::plus);
        }
        return deltas;
    }

    /**
     * 관여 계정의 잔고 행을 account_id 오름차순으로 잠그고, 사용자 계정이 음수가 되는지 먼저 판정한다.
     * 잠금 순서가 전역으로 같으므로 서로 다른 트랜잭션이 교착에 빠지지 않는다.
     */
    private void lockAndValidate(Map<AccountKey, Long> accountIds, Map<Long, Money> deltas) {
        List<Long> ordered = deltas.keySet().stream().sorted().toList();

        Map<Long, AccountKey> keyById = new LinkedHashMap<>();
        accountIds.forEach((key, id) -> keyById.put(id, key));

        Map<Long, BigDecimal> balances = lockAndRead(ordered);

        for (Long accountId : ordered) {
            BigDecimal current = balances.get(accountId);

            AccountKey key = keyById.get(accountId);
            Money delta = deltas.get(accountId);
            Money currentMoney = new Money(key.asset(), current);
            Money next = currentMoney.plus(delta);

            if (key.ownerType() == OwnerType.USER && next.isNegative()) {
                throw new InsufficientFundsException(key, delta.negate(), currentMoney);
            }
        }
    }

    /** 분개선을 한 번의 배치로 넣는다. 줄마다 왕복하면 체결 하나에 8회가 된다. */
    private void insertLines(long entryId, JournalEntry entry, Map<AccountKey, Long> accountIds) {
        List<Object[]> batch = new ArrayList<>(entry.lines().size());
        for (JournalLine line : entry.lines()) {
            batch.add(new Object[] { entryId, accountIds.get(line.account()), line.asset().code(),
                    line.direction().name(), line.amount().amount() });
        }
        batchJdbc.batchUpdate("""
                INSERT INTO journal_lines (entry_id, account_id, asset, direction, amount)
                VALUES (?, ?, ?, ?, ?)
                """, batch);
    }

    private void applyDeltas(Map<Long, Money> deltas) {
        try {
            // 계정 오름차순으로 묶어 한 번에 보낸다. 잠금은 이미 같은 순서로 잡아 두었다.
            List<Object[]> batch = new ArrayList<>(deltas.size());
            for (Long accountId : deltas.keySet().stream().sorted().toList()) {
                batch.add(new Object[] { deltas.get(accountId).amount(), accountId });
            }
            batchJdbc.batchUpdate("""
                    UPDATE balances
                       SET balance = balance + ?, version = version + 1, updated_at = now()
                     WHERE account_id = ?
                    """, batch);
        } catch (DataIntegrityViolationException e) {
            if (String.valueOf(e.getMessage()).contains(USER_NON_NEGATIVE_CONSTRAINT)) {
                throw new LedgerException("DB 제약이 음수 잔고를 차단했습니다 (애플리케이션 선검증을 통과한 버그)", e);
            }
            throw e;
        }
    }

    @Override
    public Optional<PostedEntry> findByRef(EntryRef ref) {
        var header = jdbc.sql("""
                        SELECT id, event_type, occurred_at, recorded_at
                          FROM journal_entries
                         WHERE ref_type = ? AND ref_id = ?
                        """)
                .params(ref.type(), ref.id())
                .query((rs, rowNum) -> new Object[] {
                        rs.getLong("id"),
                        EventType.valueOf(rs.getString("event_type")),
                        rs.getTimestamp("occurred_at").toInstant(),
                        rs.getTimestamp("recorded_at").toInstant() })
                .optional();

        if (header.isEmpty()) {
            return Optional.empty();
        }
        Object[] h = header.get();
        long id = (Long) h[0];

        List<JournalLine> lines = jdbc.sql("""
                        SELECT a.owner_type, a.owner_id, a.asset, a.purpose, l.direction, l.amount
                          FROM journal_lines l
                          JOIN accounts a ON a.id = l.account_id
                         WHERE l.entry_id = ?
                         ORDER BY l.id
                        """)
                .param(id)
                .query((rs, rowNum) -> toLine(rs.getString("owner_type"), rs.getString("owner_id"),
                        rs.getString("asset"), rs.getString("purpose"),
                        rs.getString("direction"), rs.getBigDecimal("amount")))
                .list();

        return Optional.of(new PostedEntry(id, ref, (EventType) h[1], (Instant) h[2], (Instant) h[3], lines, false));
    }

    private JournalLine toLine(String ownerType, String ownerId, String assetCode,
                               String purpose, String direction, BigDecimal amount) {
        Asset asset = Assets.of(assetCode);
        AccountKey key = new AccountKey(OwnerType.valueOf(ownerType), ownerId, asset,
                AccountPurpose.valueOf(purpose));
        return new JournalLine(key, Direction.valueOf(direction), new Money(asset, amount));
    }

    @Override
    public Money balanceOf(AccountKey key) {
        return jdbc.sql("""
                        SELECT b.balance
                          FROM balances b
                          JOIN accounts a ON a.id = b.account_id
                         WHERE a.owner_type = ? AND a.owner_id = ? AND a.asset = ? AND a.purpose = ?
                        """)
                .params(key.ownerType().name(), key.ownerId(), key.asset().code(), key.purpose().name())
                .query(BigDecimal.class)
                .optional()
                .map(value -> new Money(key.asset(), value))
                .orElseGet(() -> Money.zero(key.asset()));
    }

    @Override
    public List<BalanceSnapshot> balances() {
        return jdbc.sql("""
                        SELECT b.account_id, a.owner_type, a.owner_id, a.asset, a.purpose, b.balance, b.version
                          FROM balances b
                          JOIN accounts a ON a.id = b.account_id
                         ORDER BY b.account_id
                        """)
                .query((rs, rowNum) -> {
                    Asset asset = Assets.of(rs.getString("asset"));
                    AccountKey key = new AccountKey(OwnerType.valueOf(rs.getString("owner_type")),
                            rs.getString("owner_id"), asset, AccountPurpose.valueOf(rs.getString("purpose")));
                    return new BalanceSnapshot(rs.getLong("account_id"), key,
                            new Money(asset, rs.getBigDecimal("balance")), rs.getLong("version"));
                })
                .list();
    }

    @Override
    public Map<AccountKey, Money> derivedBalances() {
        Map<AccountKey, Money> result = new LinkedHashMap<>();
        jdbc.sql("""
                        SELECT a.owner_type, a.owner_id, a.asset, a.purpose,
                               COALESCE(SUM(CASE l.direction WHEN 'DEBIT' THEN l.amount ELSE -l.amount END), 0) AS net
                          FROM accounts a
                          LEFT JOIN journal_lines l ON l.account_id = a.id
                         GROUP BY a.id, a.owner_type, a.owner_id, a.asset, a.purpose
                         ORDER BY a.id
                        """)
                .query((rs, rowNum) -> {
                    Asset asset = Assets.of(rs.getString("asset"));
                    AccountKey key = new AccountKey(OwnerType.valueOf(rs.getString("owner_type")),
                            rs.getString("owner_id"), asset, AccountPurpose.valueOf(rs.getString("purpose")));
                    return Map.entry(key, new Money(asset, rs.getBigDecimal("net")));
                })
                .list()
                .forEach(e -> result.put(e.getKey(), e.getValue()));
        return result;
    }

    @Override
    public Map<Asset, Money> derivedAssetTotals() {
        Map<Asset, Money> result = new LinkedHashMap<>();
        List<Object[]> rows = jdbc.sql("""
                        SELECT asset,
                               COALESCE(SUM(CASE direction WHEN 'DEBIT' THEN amount ELSE -amount END), 0) AS net
                          FROM journal_lines
                         GROUP BY asset
                         ORDER BY asset
                        """)
                .query((rs, rowNum) -> new Object[] { rs.getString("asset"), rs.getBigDecimal("net") })
                .list();

        List<Object[]> sorted = new ArrayList<>(rows);
        sorted.sort(Comparator.comparing(row -> (String) row[0]));
        for (Object[] row : sorted) {
            Asset asset = Assets.of((String) row[0]);
            result.put(asset, new Money(asset, (BigDecimal) row[1]));
        }
        return result;
    }
}
