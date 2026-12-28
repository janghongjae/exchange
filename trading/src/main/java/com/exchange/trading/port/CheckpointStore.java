package com.exchange.trading.port;

/**
 * 심볼별로 "원장에 반영을 마친 마지막 시퀀스"를 들고 있다.
 * <p>
 * 이 값보다 작거나 같은 명령은 재생 시 건너뛴다.
 * 건너뛰지 않으면 체결 수량이 두 번 더해진다.
 */
public interface CheckpointStore {

    long projectedSequence(String symbolId);

    /**
     * 체크포인트를 전진시킨다.
     * <b>해당 명령의 원장·주문 갱신과 같은 트랜잭션 안에서</b> 호출되어야 한다.
     */
    void advance(String symbolId, long sequence);
}
