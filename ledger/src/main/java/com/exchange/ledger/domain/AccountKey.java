package com.exchange.ledger.domain;

import java.util.Objects;

/**
 * 계정의 논리 식별자. DB 의 surrogate id 와 달리 도메인 코드에서 바로 쓸 수 있다.
 * {@code accounts} 테이블의 UNIQUE 제약과 1:1 로 대응한다.
 */
public record AccountKey(OwnerType ownerType, String ownerId, Asset asset, AccountPurpose purpose) {

    /** 시스템 계정의 소유자 id. */
    public static final String EXCHANGE = "EXCHANGE";

    public AccountKey {
        Objects.requireNonNull(ownerType, "ownerType");
        Objects.requireNonNull(ownerId, "ownerId");
        Objects.requireNonNull(asset, "asset");
        Objects.requireNonNull(purpose, "purpose");
        if (ownerId.isBlank()) {
            throw new IllegalArgumentException("ownerId must not be blank");
        }
        if (purpose.requiredOwner() != ownerType) {
            throw new IllegalArgumentException(
                    "%s 계정은 %s 소유여야 합니다".formatted(purpose, purpose.requiredOwner()));
        }
    }

    public static AccountKey userAvailable(String userId, Asset asset) {
        return new AccountKey(OwnerType.USER, userId, asset, AccountPurpose.AVAILABLE);
    }

    public static AccountKey userLocked(String userId, Asset asset) {
        return new AccountKey(OwnerType.USER, userId, asset, AccountPurpose.LOCKED);
    }

    public static AccountKey feeIncome(Asset asset) {
        return new AccountKey(OwnerType.SYSTEM, EXCHANGE, asset, AccountPurpose.FEE_INCOME);
    }

    public static AccountKey gateway(Asset asset) {
        return new AccountKey(OwnerType.SYSTEM, EXCHANGE, asset, AccountPurpose.GATEWAY);
    }

    @Override
    public String toString() {
        return "%s:%s:%s:%s".formatted(ownerType, ownerId, asset.code(), purpose);
    }
}
