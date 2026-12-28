package com.exchange.trading.application;

import com.exchange.ledger.application.LedgerService;
import com.exchange.ledger.domain.AccountKey;
import com.exchange.ledger.domain.Asset;
import com.exchange.ledger.domain.EntryRef;
import com.exchange.ledger.domain.Money;
import com.exchange.ledger.port.LedgerRepository;
import com.exchange.trading.domain.SymbolRegistry;
import com.exchange.trading.domain.TradingSymbol;

import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** 잔고 조회와 입금. 입금은 외부 입출금 게이트웨이를 대신하는 자리다. */
public final class AccountService {

    private final LedgerService ledger;
    private final LedgerRepository ledgerRepository;
    private final SymbolRegistry symbols;
    private final Clock clock;

    public AccountService(LedgerService ledger, SymbolRegistry symbols, Clock clock) {
        this.ledger = ledger;
        this.ledgerRepository = ledger.repository();
        this.symbols = symbols;
        this.clock = clock;
    }

    /**
     * 입금. {@code reference} 가 외부 입금 건의 식별자 역할을 하므로
     * 같은 값으로 다시 호출해도 잔고는 한 번만 늘어난다.
     */
    public Money deposit(String userId, Money amount, String reference) {
        ledger.deposit(userId, amount, EntryRef.of("DEPOSIT", reference), clock.instant());
        return ledgerRepository.balanceOf(AccountKey.userAvailable(userId, amount.asset()));
    }

    public List<AssetBalance> balances(String userId) {
        List<AssetBalance> balances = new ArrayList<>();
        for (Asset asset : tradableAssets()) {
            balances.add(new AssetBalance(asset,
                    ledgerRepository.balanceOf(AccountKey.userAvailable(userId, asset)),
                    ledgerRepository.balanceOf(AccountKey.userLocked(userId, asset))));
        }
        return balances;
    }

    private Set<Asset> tradableAssets() {
        Set<Asset> assets = new LinkedHashSet<>();
        for (TradingSymbol symbol : symbols.all()) {
            assets.add(symbol.base());
            assets.add(symbol.quote());
        }
        return assets;
    }

    /**
     * @param available 자유롭게 쓸 수 있는 잔고
     * @param locked    미체결 주문에 묶인 잔고
     */
    public record AssetBalance(Asset asset, Money available, Money locked) {

        public Money total() {
            return available.plus(locked);
        }
    }
}
