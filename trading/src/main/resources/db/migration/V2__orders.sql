-- 주문 저장소
--
-- 설계 원칙
--  1. orders.id 가 곧 매칭 엔진의 주문 id 다. 엔진에 넣기 전에 DB 가 id 를 발급한다.
--     엔진이 스스로 id 를 만들지 않아야 재생(replay)이 같은 결과를 내기 때문이다.
--  2. (user_id, client_order_id) 유니크가 주문 접수의 멱등성 방어선이다.
--     네트워크 재시도로 같은 요청이 두 번 와도 주문은 하나만 생긴다.
--  3. locked_total / locked_used 로 주문별 잠금 잔액을 추적한다.
--     원장의 LOCKED 계정은 사용자·자산 단위라 "이 주문이 얼마를 아직 물고 있는지"를 알 수 없다.
--     지정가 매수가 더 싼 가격에 체결되면 차액이 남고, 그 차액은 주문 종료 시 돌려줘야 한다.

CREATE TABLE orders (
    id              BIGSERIAL   PRIMARY KEY,
    client_order_id VARCHAR(64) NOT NULL,
    user_id         VARCHAR(64) NOT NULL,
    symbol_id       VARCHAR(32) NOT NULL,
    side            VARCHAR(8)  NOT NULL,
    type            VARCHAR(8)  NOT NULL,
    time_in_force   VARCHAR(8)  NOT NULL,

    -- 엔진과 같은 표현. long 스케일드 정수.
    price           BIGINT      NOT NULL,
    quantity        BIGINT      NOT NULL,
    filled_quantity BIGINT      NOT NULL DEFAULT 0,

    -- 주문이 묶어 둔 자금. 원장과 같은 표현.
    locked_asset    VARCHAR(16)    NOT NULL,
    locked_total    NUMERIC(38,18) NOT NULL,
    locked_used     NUMERIC(38,18) NOT NULL DEFAULT 0,

    status          VARCHAR(20) NOT NULL,
    reject_reason   VARCHAR(32),
    sequence        BIGINT,

    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT now(),

    CONSTRAINT orders_client_id_uq UNIQUE (user_id, client_order_id),
    CONSTRAINT orders_side_ck   CHECK (side IN ('BUY', 'SELL')),
    CONSTRAINT orders_type_ck   CHECK (type IN ('LIMIT', 'MARKET')),
    CONSTRAINT orders_tif_ck    CHECK (time_in_force IN ('GTC', 'IOC', 'FOK')),
    CONSTRAINT orders_status_ck CHECK (status IN ('NEW', 'OPEN', 'PARTIALLY_FILLED',
                                                  'FILLED', 'CANCELED', 'REJECTED')),
    CONSTRAINT orders_quantity_ck CHECK (quantity > 0),
    -- 체결 수량이 주문 수량을 넘을 수 없다. 엔진 버그가 DB 까지 오면 여기서 막힌다.
    CONSTRAINT orders_filled_ck   CHECK (filled_quantity >= 0 AND filled_quantity <= quantity),
    -- 쓴 잠금이 잠근 총액을 넘을 수 없다.
    CONSTRAINT orders_locked_ck   CHECK (locked_used >= 0 AND locked_used <= locked_total)
);

CREATE INDEX orders_user_idx       ON orders (user_id, created_at DESC);
CREATE INDEX orders_open_idx       ON orders (symbol_id, status) WHERE status IN ('OPEN', 'PARTIALLY_FILLED');
