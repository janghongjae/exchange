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
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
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
    private final TransactionTemplate tx;
    private final Map<AccountKey, Long> accountIdCache = new ConcurrentHashMap<>();

    public JdbcLedgerRepository(DataSource dataSource) {
        this.jdbc = JdbcClient.create(dataSource);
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
        for (Long accountId : accountIdsAscending) {
            jdbc.sql("SELECT balance FROM balances WHERE account_id = ? FOR UPDATE")
                    .param(accountId)
                    .query(BigDecimal.class)
                    .single();
        }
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
            Optional<Long> entryId = insertHeader(entry);
            if (entryId.isEmpty()) {
                // 같은 ref 가 이미 기록되어 있다. 원장은 움직이지 않는다.
                return findByRef(entry.ref())
                        .orElseThrow(() -> new LedgerException("ref 충돌이 났지만 기존 분개를 찾을 수 없습니다: " + entry.ref()))
                        .asReplay();
            }
            long id = entryId.get();

            Map<Long, Money> deltas = aggregateDeltas(entry, accountIds);

            lockAndValidate(accountIds, deltas);
            insertLines(id, entry, accountIds);
            applyDeltas(deltas);

            Instant recordedAt = jdbc.sql("SELECT recorded_at FROM journal_entries WHERE id = ?")
                    .param(id)
                    .query(Timestamp.class)
                    .single()
                    .toInstant();

            return new PostedEntry(id, entry.ref(), entry.eventType(), entry.occurredAt(),
                    recordedAt, entry.lines(), false);
        });
    }

    private Optional<Long> insertHeader(JournalEntry entry) {
        return jdbc.sql("""
                        INSERT INTO journal_entries (event_type, ref_type, ref_id, occurred_at)
                        VALUES (?, ?, ?, ?)
                        ON CONFLICT (ref_type, ref_id) DO NOTHING
                        RETURNING id
                        """)
                .params(entry.eventType().name(), entry.ref().type(), entry.ref().id(),
                        Timestamp.from(entry.occurredAt()))
                .query(Long.class)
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

        for (Long accountId : ordered) {
            BigDecimal current = jdbc.sql("SELECT balance FROM balances WHERE account_id = ? FOR UPDATE")
                    .param(accountId)
                    .query(BigDecimal.class)
                    .single();

            AccountKey key = keyById.get(accountId);
            Money delta = deltas.get(accountId);
            Money currentMoney = new Money(key.asset(), current);
            Money next = currentMoney.plus(delta);

            if (key.ownerType() == OwnerType.USER && next.isNegative()) {
                throw new InsufficientFundsException(key, delta.negate(), currentMoney);
            }
        }
    }

    private void insertLines(long entryId, JournalEntry entry, Map<AccountKey, Long> accountIds) {
        for (JournalLine line : entry.lines()) {
            jdbc.sql("""
                            INSERT INTO journal_lines (entry_id, account_id, asset, direction, amount)
                            VALUES (?, ?, ?, ?, ?)
                            """)
                    .params(entryId,
                            accountIds.get(line.account()),
                            line.asset().code(),
                            line.direction().name(),
                            line.amount().amount())
                    .update();
        }
    }

    private void applyDeltas(Map<Long, Money> deltas) {
        try {
            for (Long accountId : deltas.keySet().stream().sorted().toList()) {
                jdbc.sql("""
                                UPDATE balances
                                   SET balance = balance + ?, version = version + 1, updated_at = now()
                                 WHERE account_id = ?
                                """)
                        .params(deltas.get(accountId).amount(), accountId)
                        .update();
            }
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
