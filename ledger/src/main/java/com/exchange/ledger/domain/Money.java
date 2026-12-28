package com.exchange.ledger.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Objects;

/**
 * 자산이 결합된 금액. 내부 표현은 {@link BigDecimal} 이며 절대 double 을 쓰지 않는다.
 * <p>
 * 생성 시 자산의 scale 로 정규화하므로 {@code equals} 가 scale 에 영향을 받지 않는다.
 * ({@code BigDecimal.equals} 는 1.0 과 1.00 을 다르게 보기 때문에 정규화가 필요하다.)
 * <p>
 * 부호를 허용한다. 사용자 계정 잔고는 음수가 될 수 없지만
 * 게이트웨이·수수료 같은 반대부호 계정의 잔고는 음수가 정상이다.
 */
public record Money(Asset asset, BigDecimal amount) implements Comparable<Money> {

    public Money {
        Objects.requireNonNull(asset, "asset");
        Objects.requireNonNull(amount, "amount");
        if (amount.scale() > asset.scale() && amount.stripTrailingZeros().scale() > asset.scale()) {
            throw new IllegalArgumentException(
                    "%s 는 소수점 %d 자리까지만 표현할 수 있습니다: %s".formatted(asset.code(), asset.scale(), amount.toPlainString()));
        }
        amount = amount.setScale(asset.scale(), RoundingMode.UNNECESSARY);
    }

    public static Money of(Asset asset, String amount) {
        return new Money(asset, new BigDecimal(amount));
    }

    public static Money of(Asset asset, long amount) {
        return new Money(asset, BigDecimal.valueOf(amount));
    }

    public static Money zero(Asset asset) {
        return new Money(asset, BigDecimal.ZERO);
    }

    public Money plus(Money other) {
        requireSameAsset(other);
        return new Money(asset, amount.add(other.amount));
    }

    public Money minus(Money other) {
        requireSameAsset(other);
        return new Money(asset, amount.subtract(other.amount));
    }

    public Money negate() {
        return new Money(asset, amount.negate());
    }

    public boolean isZero() {
        return amount.signum() == 0;
    }

    public boolean isPositive() {
        return amount.signum() > 0;
    }

    public boolean isNegative() {
        return amount.signum() < 0;
    }

    @Override
    public int compareTo(Money other) {
        requireSameAsset(other);
        return amount.compareTo(other.amount);
    }

    private void requireSameAsset(Money other) {
        if (!asset.equals(other.asset)) {
            throw new IllegalArgumentException("asset mismatch: %s vs %s".formatted(asset, other.asset));
        }
    }

    @Override
    public String toString() {
        return amount.toPlainString() + " " + asset.code();
    }
}
