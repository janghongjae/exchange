package com.exchange.ledger.application;

import com.exchange.ledger.domain.AccountKey;
import com.exchange.ledger.domain.Asset;
import com.exchange.ledger.domain.EntryRef;
import com.exchange.ledger.domain.EventType;
import com.exchange.ledger.domain.JournalEntry;
import com.exchange.ledger.domain.Money;
import com.exchange.ledger.port.LedgerRepository;
import com.exchange.ledger.port.PostedEntry;

import java.time.Instant;
import java.util.Objects;

/**
 * 원장에 대한 애플리케이션 서비스. 자주 쓰는 자금 흐름을 분개로 번역한다.
 * <p>
 * 모든 메서드는 {@link EntryRef} 를 받는다. 호출자가 사건의 식별자를 주도록 강제해
 * 재시도·중복 전달이 원장을 두 번 움직이지 못하게 한다.
 */
public class LedgerService {

    private final LedgerRepository repository;

    public LedgerService(LedgerRepository repository) {
        this.repository = Objects.requireNonNull(repository, "repository");
    }

    /** 외부 입금. 게이트웨이 계정에서 사용자 가용 잔고로. */
    public PostedEntry deposit(String userId, Money amount, EntryRef ref, Instant occurredAt) {
        Asset asset = amount.asset();
        return post(JournalEntry.builder(EventType.DEPOSIT, ref, occurredAt)
                .transfer(AccountKey.gateway(asset), AccountKey.userAvailable(userId, asset), amount)
                .build());
    }

    /** 외부 출금. 잔고가 모자라면 {@code InsufficientFundsException}. */
    public PostedEntry withdraw(String userId, Money amount, EntryRef ref, Instant occurredAt) {
        Asset asset = amount.asset();
        return post(JournalEntry.builder(EventType.WITHDRAWAL, ref, occurredAt)
                .transfer(AccountKey.userAvailable(userId, asset), AccountKey.gateway(asset), amount)
                .build());
    }

    /** 주문 접수 시 자금 잠금. AVAILABLE → LOCKED 이체로 표현된다. */
    public PostedEntry lockForOrder(String userId, Money amount, String orderId, Instant occurredAt) {
        Asset asset = amount.asset();
        return post(JournalEntry.builder(EventType.ORDER_LOCK, EntryRef.of("ORDER_LOCK", orderId), occurredAt)
                .transfer(AccountKey.userAvailable(userId, asset), AccountKey.userLocked(userId, asset), amount)
                .build());
    }

    /** 주문 취소·잔량 소멸 시 잠금 해제. */
    public PostedEntry unlock(String userId, Money amount, String orderId, Instant occurredAt) {
        Asset asset = amount.asset();
        return post(JournalEntry.builder(EventType.ORDER_UNLOCK, EntryRef.of("ORDER_UNLOCK", orderId), occurredAt)
                .transfer(AccountKey.userLocked(userId, asset), AccountKey.userAvailable(userId, asset), amount)
                .build());
    }

    /**
     * 체결 정산. 자산 이동과 수수료를 하나의 분개로 묶는다.
     * <p>
     * 한 분개로 묶는 것이 핵심이다. 자산 이동만 반영되고 수수료가 누락되는 중간 상태가
     * 원장에 존재할 수 없게 된다.
     */
    public PostedEntry settleTrade(TradeSettlement t) {
        Asset base = t.baseAmount().asset();
        Asset quote = t.quoteAmount().asset();

        JournalEntry.Builder builder = JournalEntry
                .builder(EventType.TRADE, EntryRef.trade(t.tradeId()), t.occurredAt())
                // 기초자산: 매도자의 잠긴 물량 → 매수자 가용 잔고
                .transfer(AccountKey.userLocked(t.sellerId(), base),
                        AccountKey.userAvailable(t.buyerId(), base), t.baseAmount())
                // 기준자산: 매수자의 잠긴 대금 → 매도자 가용 잔고
                .transfer(AccountKey.userLocked(t.buyerId(), quote),
                        AccountKey.userAvailable(t.sellerId(), quote), t.quoteAmount());

        if (t.buyerFee().isPositive()) {
            builder.transfer(AccountKey.userAvailable(t.buyerId(), base), AccountKey.feeIncome(base), t.buyerFee());
        }
        if (t.sellerFee().isPositive()) {
            builder.transfer(AccountKey.userAvailable(t.sellerId(), quote), AccountKey.feeIncome(quote), t.sellerFee());
        }
        return post(builder.build());
    }

    /** 임의 분개. 정정(역분개)이나 테스트용. */
    public PostedEntry post(JournalEntry entry) {
        return repository.append(entry);
    }

    public Money availableBalance(String userId, Asset asset) {
        return repository.balanceOf(AccountKey.userAvailable(userId, asset));
    }

    public Money lockedBalance(String userId, Asset asset) {
        return repository.balanceOf(AccountKey.userLocked(userId, asset));
    }

    public LedgerRepository repository() {
        return repository;
    }
}
