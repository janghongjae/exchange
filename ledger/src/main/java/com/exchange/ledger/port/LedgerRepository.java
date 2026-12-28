package com.exchange.ledger.port;

import com.exchange.ledger.domain.AccountKey;
import com.exchange.ledger.domain.Asset;
import com.exchange.ledger.domain.EntryRef;
import com.exchange.ledger.domain.JournalEntry;
import com.exchange.ledger.domain.Money;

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
