package com.exchange.engine;

import java.util.Objects;

/**
 * 엔진 입력. <b>결정론의 핵심</b>이 여기에 있다.
 * <p>
 * 엔진은 시계도 난수도 ID 생성기도 갖지 않는다. 시각과 식별자는 전부 명령에 실려 들어온다.
 * 그래서 같은 명령 스트림을 다시 흘려 넣으면 언제 어디서 실행하든 같은 이벤트가 나온다.
 * WAL 재생으로 장애 복구가 가능한 것, 버그를 재현할 수 있는 것 모두 이 성질 위에 서 있다.
 *
 * @see MatchingEngine
 */
public sealed interface Command permits Command.PlaceOrder, Command.CancelOrder {

    /** 시퀀서(WAL)가 매긴 단조 증가 번호. 엔진은 이 순서대로만 처리한다. */
    long sequence();

    /** 명령이 접수된 시각(epoch micros). 엔진이 아니라 호출자가 넣는다. */
    long timestamp();

    /** 주문 접수. {@code orderId} 도 엔진 바깥에서 부여한다. */
    record PlaceOrder(
            long sequence,
            long timestamp,
            long orderId,
            String clientOrderId,
            String userId,
            Side side,
            OrderType type,
            TimeInForce timeInForce,
            long price,
            long quantity) implements Command {

        public PlaceOrder {
            Objects.requireNonNull(clientOrderId, "clientOrderId");
            Objects.requireNonNull(userId, "userId");
            Objects.requireNonNull(side, "side");
            Objects.requireNonNull(type, "type");
            Objects.requireNonNull(timeInForce, "timeInForce");
        }
    }

    /** 주문 취소. */
    record CancelOrder(
            long sequence,
            long timestamp,
            long orderId,
            String userId) implements Command {

        public CancelOrder {
            Objects.requireNonNull(userId, "userId");
        }
    }
}
