package com.exchange.ledger.domain;

/** 계정의 용도. 사용자 자금의 "잠김" 상태도 별도 계정으로 표현한다. */
public enum AccountPurpose {

    /** 사용자가 자유롭게 쓸 수 있는 잔고. */
    AVAILABLE(OwnerType.USER),
    /** 미체결 주문에 묶인 잔고. */
    LOCKED(OwnerType.USER),
    /** 거래소 수수료 수익. */
    FEE_INCOME(OwnerType.SYSTEM),
    /** 외부 입출금 창구. 사용자 입금의 반대편이 여기에 기록된다. */
    GATEWAY(OwnerType.SYSTEM);

    private final OwnerType requiredOwner;

    AccountPurpose(OwnerType requiredOwner) {
        this.requiredOwner = requiredOwner;
    }

    public OwnerType requiredOwner() {
        return requiredOwner;
    }
}
