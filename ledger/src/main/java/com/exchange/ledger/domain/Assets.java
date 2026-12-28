package com.exchange.ledger.domain;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;

/** 알려진 자산 레지스트리. 코드 문자열을 {@link Asset} 으로 되돌릴 때 쓴다. */
public final class Assets {

    public static final Asset KRW  = new Asset("KRW", 0);
    public static final Asset BTC  = new Asset("BTC", 8);
    public static final Asset ETH  = new Asset("ETH", 18);
    public static final Asset USDT = new Asset("USDT", 6);

    private static final Map<String, Asset> BY_CODE = new LinkedHashMap<>();

    static {
        for (Asset asset : new Asset[] { KRW, BTC, ETH, USDT }) {
            BY_CODE.put(asset.code(), asset);
        }
    }

    private Assets() {
    }

    public static Asset of(String code) {
        Asset asset = BY_CODE.get(code);
        if (asset == null) {
            throw new IllegalArgumentException("unknown asset: " + code);
        }
        return asset;
    }

    public static Collection<Asset> all() {
        return BY_CODE.values();
    }
}
