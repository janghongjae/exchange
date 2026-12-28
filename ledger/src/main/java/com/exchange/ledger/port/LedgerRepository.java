package com.exchange.ledger.port;

import com.exchange.ledger.domain.AccountKey;
import com.exchange.ledger.domain.Asset;
import com.exchange.ledger.domain.EntryRef;
import com.exchange.ledger.domain.JournalEntry;
import com.exchange.ledger.domain.Money;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 원장 저장소 포트. 도메인은 이 인터페이스만 알고 JDBC·SQL 은 어댑터에 가둔다.
 * <p>
 * {@code derived*} 메서드는 잔고 캐시를 믿지 않고 {@code journal_lines} 에서 직접 합산한다.
 * 대사(reconciliation)가 캐시와 원본을 비교할 수 있어야 하기 때문이다.
 */
public interface LedgerRepository {

    /** 계정을 보장하고 내부 id 를 돌려준다. 이미 있으면 기존 id. */
    long ensureAccount(AccountKey key);

    /**
     * 여러 계정을 한 번에 보장한다. <b>트랜잭션 밖에서</b> 부르는 것을 전제로 한다.
     *
     * @return 계정 id 오름차순 목록. 그대로 {@link #lockBalances} 에 넘긴다.
     */
    List<Long> ensureAccounts(Collection<AccountKey> keys);

    /**
     * 잔고 행을 잠근다. <b>진행 중인 트랜잭션 안에서</b> 불러야 한다.
     * <p>
     * 여러 분개를 한 트랜잭션에 담을 때 필요하다. 분개마다 잠그면 트랜잭션이 누적해 쥐는
     * 잠금의 순서가 보장되지 않아 교착이 생긴다. 필요한 행을 미리 오름차순으로 전부 잠가 두면
     * 어떤 트랜잭션끼리도 순환 대기가 만들어지지 않는다.
     *
     * @param accountIdsAscending 반드시 오름차순이어야 한다
     */
    void lockBalances(List<Long> accountIdsAscending);

    /**
     * 분개를 기록한다. 같은 ref 가 이미 있으면 아무것도 바꾸지 않고
     * {@link PostedEntry#alreadyExisted()} 가 true 인 기존 분개를 돌려준다.
     */
    PostedEntry append(JournalEntry entry);

    Optional<PostedEntry> findByRef(EntryRef ref);

    /** 잔고 캐시에서 읽은 잔고. */
    Money balanceOf(AccountKey key);

    List<BalanceSnapshot> balances();

    /** 원장에서 직접 합산한 계정별 잔고. 대사용. */
    Map<AccountKey, Money> derivedBalances();

    /** 원장에서 직접 합산한 자산별 총합. 모두 0 이어야 한다. */
    Map<Asset, Money> derivedAssetTotals();
}
