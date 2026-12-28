package com.exchange.trading.domain;

import com.exchange.engine.Notional;
import com.exchange.engine.Symbol;
import com.exchange.ledger.domain.Asset;
import com.exchange.ledger.domain.Money;

import java.math.BigDecimal;
import java.util.Objects;

/**
 * 매칭 엔진의 심볼과 원장의 자산을 묶는다. 두 세계의 표현이 어긋나지 않게 하는 지점이다.
 * <p>
 * 엔진은 {@code long} 스케일드 정수로, 원장은 {@link java.math.BigDecimal} 로 금액을 다룬다.
 * 그 변환이 틀리면 돈이 조용히 100배가 되거나 사라진다.
 * 그래서 생성 시점에 <b>양쪽의 스케일이 일치하는지 검증</b>하고, 변환은 이 클래스만 수행한다.
 */
public record TradingSymbol(Symbol engine, Asset base, Asset quote, FeePolicy fees) {

    public TradingSymbol {
        Objects.requireNonNull(engine, "engine");
        Objects.requireNonNull(base, "base");
        Objects.requireNonNull(quote, "quote");
        Objects.requireNonNull(fees, "fees");

        if (!engine.baseAsset().equals(base.code()) || !engine.quoteAsset().equals(quote.code())) {
            throw new IllegalArgumentException(
                    "엔진 심볼과 원장 자산이 다릅니다: %s/%s vs %s/%s"
                            .formatted(engine.baseAsset(), engine.quoteAsset(), base.code(), quote.code()));
        }
        // 엔진의 수량 스케일 = 기초자산 소수점 자릿수, 가격 스케일 = 기준자산 소수점 자릿수.
        // 이 둘이 어긋나면 변환에서 금액이 자릿수만큼 틀어진다.
        if (engine.quantityScale() != base.scale()) {
            throw new IllegalArgumentException("수량 스케일이 기초자산과 다릅니다: %d vs %d"
                    .formatted(engine.quantityScale(), base.scale()));
        }
        if (engine.priceScale() != quote.scale()) {
            throw new IllegalArgumentException("가격 스케일이 기준자산과 다릅니다: %d vs %d"
                    .formatted(engine.priceScale(), quote.scale()));
        }
    }

    public String id() {
        return engine.id();
    }

    /** 엔진의 수량 정수를 원장 금액으로. */
    public Money baseAmount(long scaled) {
        return new Money(base, BigDecimal.valueOf(scaled, base.scale()));
    }

    /** 엔진의 가격·대금 정수를 원장 금액으로. */
    public Money quoteAmount(long scaled) {
        return new Money(quote, BigDecimal.valueOf(scaled, quote.scale()));
    }

    /** 체결대금 = price × quantity ÷ 10^quantityScale. 엔진과 같은 계산을 쓴다. */
    public long notional(long price, long quantity) {
        return Notional.notional(price, quantity, engine.quantityScale());
    }
}
