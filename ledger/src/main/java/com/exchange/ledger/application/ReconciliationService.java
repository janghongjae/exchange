package com.exchange.ledger.application;

import com.exchange.ledger.domain.AccountKey;
import com.exchange.ledger.domain.Asset;
import com.exchange.ledger.domain.Money;
import com.exchange.ledger.port.BalanceSnapshot;
import com.exchange.ledger.port.LedgerRepository;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 대사(reconciliation). 잔고 캐시를 믿지 않고 원장에서 다시 계산해 두 값을 비교한다.
 * <p>
 * 검사하는 불변식은 두 가지다.
 * <ol>
 *   <li><b>자산별 전 계정 합계 = 0</b> — 복식부기가 지켜졌는지. 깨지면 원장이 손상된 것이다.</li>
 *   <li><b>잔고 캐시 = 원장 도출값</b> — 캐시 갱신 경로가 맞는지.</li>
 * </ol>
 * 운영에서는 이 작업을 일 마감 배치로 돌리고, 결과가 clean 이 아니면 거래를 멈추고 알람을 띄운다.
 */
public class ReconciliationService {

    private final LedgerRepository repository;
    private final Clock clock;

    public ReconciliationService(LedgerRepository repository) {
        this(repository, Clock.systemUTC());
    }

    public ReconciliationService(LedgerRepository repository, Clock clock) {
        this.repository = repository;
        this.clock = clock;
    }

    public ReconciliationReport verify() {
        List<ReconciliationReport.AssetImbalance> imbalances = new ArrayList<>();
        for (Map.Entry<Asset, Money> entry : repository.derivedAssetTotals().entrySet()) {
            if (!entry.getValue().isZero()) {
                imbalances.add(new ReconciliationReport.AssetImbalance(entry.getKey(), entry.getValue()));
            }
        }

        Map<AccountKey, Money> derived = repository.derivedBalances();
        List<ReconciliationReport.BalanceMismatch> mismatches = new ArrayList<>();
        for (BalanceSnapshot snapshot : repository.balances()) {
            Money expected = derived.getOrDefault(snapshot.account(), Money.zero(snapshot.account().asset()));
            if (snapshot.balance().compareTo(expected) != 0) {
                mismatches.add(new ReconciliationReport.BalanceMismatch(
                        snapshot.account(), snapshot.balance(), expected));
            }
        }

        return new ReconciliationReport(clock.instant(), List.copyOf(imbalances), List.copyOf(mismatches));
    }
}
