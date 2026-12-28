package com.exchange.ledger.application;

import com.exchange.ledger.domain.AccountKey;
import com.exchange.ledger.domain.Asset;
import com.exchange.ledger.domain.Money;

import java.time.Instant;
import java.util.List;
import java.util.stream.Collectors;

/** 대사 결과. {@link #isClean()} 이 false 면 즉시 알람 대상이다. */
public record ReconciliationReport(
        Instant checkedAt,
        List<AssetImbalance> assetImbalances,
        List<BalanceMismatch> balanceMismatches) {

    /** 자산별 전 계정 합계가 0이 아닌 경우. 원장 자체가 깨졌다는 뜻이다. */
    public record AssetImbalance(Asset asset, Money net) {
    }

    /** 잔고 캐시와 원장 도출값이 다른 경우. 캐시 갱신 경로에 버그가 있다는 뜻이다. */
    public record BalanceMismatch(AccountKey account, Money cached, Money derived) {
    }

    public boolean isClean() {
        return assetImbalances.isEmpty() && balanceMismatches.isEmpty();
    }

    public String describe() {
        if (isClean()) {
            return "대사 정상 (%s)".formatted(checkedAt);
        }
        StringBuilder sb = new StringBuilder("대사 실패 (%s)".formatted(checkedAt));
        if (!assetImbalances.isEmpty()) {
            sb.append("\n  자산 합계 불일치: ").append(assetImbalances.stream()
                    .map(i -> "%s net=%s".formatted(i.asset().code(), i.net().amount().toPlainString()))
                    .collect(Collectors.joining(", ")));
        }
        if (!balanceMismatches.isEmpty()) {
            sb.append("\n  잔고 캐시 불일치: ").append(balanceMismatches.stream()
                    .map(m -> "%s cached=%s derived=%s".formatted(m.account(), m.cached(), m.derived()))
                    .collect(Collectors.joining(", ")));
        }
        return sb.toString();
    }
}
