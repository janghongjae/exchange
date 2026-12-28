package com.exchange.engine;

import java.util.Objects;

/**
 * 거래 심볼. 가격과 수량의 스케일을 함께 들고 다닌다.
 * <p>
 * 엔진 내부는 전부 {@code long} 스케일드 정수로 계산한다.
 * {@code price} 는 기초자산 1단위당 기준자산 가격을 {@code 10^priceScale} 배 한 정수,
 * {@code quantity} 는 기초자산 수량을 {@code 10^quantityScale} 배 한 정수다.
 * <p>
 * 예: KRW-BTC(priceScale=0, quantityScale=8) 에서
 * price=100_000_000(1억 원), quantity=50_000_000(0.5 BTC) → 체결대금 50_000_000 KRW.
 *
 * @param baseAsset  기초자산 코드 (사고파는 대상, 예: BTC)
 * @param quoteAsset 기준자산 코드 (값을 매기는 단위, 예: KRW)
 */
public record Symbol(String id, String baseAsset, String quoteAsset, int priceScale, int quantityScale) {

    public Symbol {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(baseAsset, "baseAsset");
        Objects.requireNonNull(quoteAsset, "quoteAsset");
        if (priceScale < 0 || priceScale > 18 || quantityScale < 0 || quantityScale > 18) {
            throw new IllegalArgumentException("scale 은 0..18 범위여야 합니다");
        }
        if (baseAsset.equals(quoteAsset)) {
            throw new IllegalArgumentException("기초자산과 기준자산이 같을 수 없습니다");
        }
    }

    public static Symbol of(String id, String base, String quote, int priceScale, int quantityScale) {
        return new Symbol(id, base, quote, priceScale, quantityScale);
    }

    @Override
    public String toString() {
        return id;
    }
}
