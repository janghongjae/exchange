package com.exchange.ledger.domain;

import java.util.Map;
import java.util.stream.Collectors;

/** 차변 합과 대변 합이 맞지 않는 분개. 생성 시점에 거부되므로 DB 까지 내려가지 않는다. */
public class UnbalancedEntryException extends LedgerException {

    public UnbalancedEntryException(EntryRef ref, Map<Asset, Money> imbalance) {
        super("분개 %s 의 차대가 일치하지 않습니다: %s".formatted(
                ref,
                imbalance.entrySet().stream()
                        .map(e -> e.getKey().code() + "=" + e.getValue().amount().toPlainString())
                        .collect(Collectors.joining(", "))));
    }
}
