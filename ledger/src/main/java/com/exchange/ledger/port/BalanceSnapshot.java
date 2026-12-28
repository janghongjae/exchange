package com.exchange.ledger.port;

import com.exchange.ledger.domain.AccountKey;
import com.exchange.ledger.domain.Money;

/** 잔고 캐시 한 행. */
public record BalanceSnapshot(long accountId, AccountKey account, Money balance, long version) {
}
