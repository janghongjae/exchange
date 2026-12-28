package com.exchange.engine;

import java.util.List;
import java.util.Objects;

/**
 * 엔진 상태의 전부. 이것만 있으면 엔진을 그대로 되살릴 수 있다.
 * <p>
 * 엔진이 결정론적이기 때문에 "상태 = 지금까지 적용한 명령들의 결과"가 성립한다.
 * 스냅샷은 그 결과를 저장해 재생 시작점을 앞으로 당기는 장치일 뿐,
 * 스냅샷 없이 처음부터 재생해도 같은 상태가 나와야 한다.
 * {@code SnapshotEquivalenceTest} 가 그 등가성을 검증한다.
 *
 * @param lastSequence 이 상태가 반영한 마지막 명령의 시퀀스
 * @param nextTradeId  다음에 발급할 체결 번호. 상태의 일부이므로 함께 저장한다.
 * @param orders       호가창에 남아 있는 주문. <b>순서가 의미를 가진다</b> —
 *                     이 순서대로 다시 넣어야 가격-시간 우선순위가 복원된다.
 */
public record EngineSnapshot(String symbolId, long lastSequence, long nextTradeId,
                             List<RestingOrderState> orders) {

    public EngineSnapshot {
        Objects.requireNonNull(symbolId, "symbolId");
        orders = List.copyOf(orders);
    }

    /** 호가창에 남아 있는 주문 하나. */
    public record RestingOrderState(
            long orderId,
            String clientOrderId,
            String userId,
            Side side,
            long price,
            long quantity,
            long remaining,
            long sequence) {

        public RestingOrderState {
            if (remaining <= 0 || remaining > quantity) {
                throw new IllegalArgumentException(
                        "잔량이 올바르지 않습니다: %d / %d".formatted(remaining, quantity));
            }
        }
    }
}
