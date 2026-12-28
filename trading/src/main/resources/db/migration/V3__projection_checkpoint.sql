-- 투영 체크포인트
--
-- 엔진 이벤트를 원장에 반영한 마지막 시퀀스를 심볼마다 기록한다.
-- 재시작 후 WAL 을 재생할 때, 이미 반영된 명령을 다시 반영하지 않기 위해서다.
--
-- 왜 필요한가:
--   원장 분개는 참조 키로 멱등이 보장되지만, 주문의 체결 수량(filled_quantity)은
--   "더하기"다. 같은 체결을 두 번 반영하면 수량이 두 배가 된다.
--   체크포인트가 그 재적용을 막는 유일한 장치다.
--
-- 왜 이 테이블이 원장·주문 갱신과 같은 트랜잭션에 들어가야 하는가:
--   명령 하나의 반영 전체와 체크포인트 전진이 원자적이어야
--   "반영은 됐는데 체크포인트는 안 올라간" 상태가 생기지 않는다.
--   그 상태로 재생하면 정확히 이중 반영이 일어난다.

CREATE TABLE projection_checkpoint (
    symbol_id          VARCHAR(32) PRIMARY KEY,
    projected_sequence BIGINT      NOT NULL,
    updated_at         TIMESTAMPTZ NOT NULL DEFAULT now(),

    CONSTRAINT projection_checkpoint_sequence_ck CHECK (projected_sequence >= 0)
);
