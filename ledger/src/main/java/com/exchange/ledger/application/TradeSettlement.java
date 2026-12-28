package com.exchange.ledger.application;

import com.exchange.ledger.domain.Money;

import java.time.Instant;

/**
 * 체결 하나를 원장에 반영하기 위한 입력.
 * <p>
 * 매칭 엔진은 이 값만 만들어 넘기고, 자금이 실제로 어떤 계정을 오가는지는 원장이 결정한다.
 *
 * @param baseAmount  거래된 기초자산 수량 (예: BTC)
 * @param quoteAmount 지급된 기준자산 금액 (예: KRW)
 * @param buyerFee    매수자가 받은 기초자산에서 떼는 수수료 (base 자산)
 * @param sellerFee   매도자가 받은 기준자산에서 떼는 수수료 (quote 자산)
 */
public record TradeSettlement(
        String tradeId,
        String buyerId,
        String sellerId,
        Money baseAmount,
        Money quoteAmount,
        Money buyerFee,
        Money sellerFee,
        Instant occurredAt) {

    public TradeSettlement {
        if (!buyerFee.asset().equals(baseAmount.asset())) {
            throw new IllegalArgumentException("매수자 수수료는 기초자산으로 받습니다");
        }
        if (!sellerFee.asset().equals(quoteAmount.asset())) {
            throw new IllegalArgumentException("매도자 수수료는 기준자산으로 받습니다");
        }
        if (buyerFee.compareTo(baseAmount) > 0 || sellerFee.compareTo(quoteAmount) > 0) {
            throw new IllegalArgumentException("수수료가 체결 금액보다 클 수 없습니다");
        }
    }
}
