-- 복식부기 원장 코어 스키마
--
-- 설계 원칙
--  1. 원장은 append-only. journal_entries / journal_lines 의 UPDATE·DELETE 는 트리거로 차단한다.
--  2. balances 는 원본이 아니라 journal_lines 에서 도출 가능한 "캐시"다.
--     진짜 잔고는 언제나 SUM(DEBIT) - SUM(CREDIT) 로 다시 계산할 수 있어야 한다.
--  3. 계정 잔고 = SUM(DEBIT) - SUM(CREDIT).
--     사용자 자산 계정은 차변 증가(양수), 외부 게이트웨이·수수료 계정은 대변 증가(음수)가 정상.
--     따라서 "자산별 전 계정 잔고 합계 = 0" 이 시스템 최상위 불변식이다.
--  4. 주문 잠금 자금은 상태 컬럼이 아니라 LOCKED 라는 별도 계정으로 표현한다.
--     잠금/해제가 전부 계정 간 이체가 되어 원장만으로 추적된다.

CREATE TABLE accounts (
    id         BIGSERIAL   PRIMARY KEY,
    owner_type VARCHAR(16) NOT NULL,
    owner_id   VARCHAR(64) NOT NULL,
    asset      VARCHAR(16) NOT NULL,
    purpose    VARCHAR(16) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),

    CONSTRAINT accounts_key_uq
        UNIQUE (owner_type, owner_id, asset, purpose),
    CONSTRAINT accounts_owner_type_ck
        CHECK (owner_type IN ('USER', 'SYSTEM')),
    CONSTRAINT accounts_purpose_ck
        CHECK (purpose IN ('AVAILABLE', 'LOCKED', 'FEE_INCOME', 'GATEWAY')),
    -- 사용자는 AVAILABLE/LOCKED 만, 시스템은 FEE_INCOME/GATEWAY 만 가질 수 있다
    CONSTRAINT accounts_owner_purpose_ck CHECK (
        (owner_type = 'USER'   AND purpose IN ('AVAILABLE', 'LOCKED')) OR
        (owner_type = 'SYSTEM' AND purpose IN ('FEE_INCOME', 'GATEWAY'))
    )
);

-- 분개 헤더. id 가 원장의 단조 증가 시퀀스 역할을 한다.
CREATE TABLE journal_entries (
    id          BIGSERIAL   PRIMARY KEY,
    event_type  VARCHAR(32) NOT NULL,
    ref_type    VARCHAR(32) NOT NULL,
    ref_id      VARCHAR(64) NOT NULL,
    occurred_at TIMESTAMPTZ NOT NULL,
    recorded_at TIMESTAMPTZ NOT NULL DEFAULT now(),

    -- 멱등성 방어선: 같은 (ref_type, ref_id) 는 두 번 기록될 수 없다.
    -- 체결 이벤트가 at-least-once 로 재전달되어도 원장은 한 번만 움직인다.
    CONSTRAINT journal_entries_ref_uq UNIQUE (ref_type, ref_id),
    CONSTRAINT journal_entries_event_type_ck
        CHECK (event_type IN ('DEPOSIT', 'WITHDRAWAL', 'ORDER_LOCK', 'ORDER_UNLOCK',
                              'TRADE', 'FEE', 'ADJUSTMENT'))
);

-- 분개선. NUMERIC(38,18) — 부동소수점은 돈에 쓰지 않는다.
CREATE TABLE journal_lines (
    id         BIGSERIAL      PRIMARY KEY,
    entry_id   BIGINT         NOT NULL REFERENCES journal_entries (id),
    account_id BIGINT         NOT NULL REFERENCES accounts (id),
    asset      VARCHAR(16)    NOT NULL,
    direction  VARCHAR(8)     NOT NULL,
    amount     NUMERIC(38, 18) NOT NULL,

    CONSTRAINT journal_lines_direction_ck CHECK (direction IN ('DEBIT', 'CREDIT')),
    -- 금액은 항상 양수. 방향은 direction 이 표현한다.
    CONSTRAINT journal_lines_amount_positive_ck CHECK (amount > 0)
);

CREATE INDEX journal_lines_entry_idx   ON journal_lines (entry_id);
CREATE INDEX journal_lines_account_idx ON journal_lines (account_id);

-- 잔고 캐시. owner_type 은 CHECK 제약을 위해 의도적으로 비정규화했다.
CREATE TABLE balances (
    account_id BIGINT         PRIMARY KEY REFERENCES accounts (id),
    owner_type VARCHAR(16)    NOT NULL,
    asset      VARCHAR(16)    NOT NULL,
    balance    NUMERIC(38, 18) NOT NULL DEFAULT 0,
    version    BIGINT         NOT NULL DEFAULT 0,
    updated_at TIMESTAMPTZ    NOT NULL DEFAULT now(),

    -- 사용자 계정은 절대 마이너스가 될 수 없다. 애플리케이션이 버그를 내도 DB 가 막는다.
    -- 시스템 계정(GATEWAY/FEE_INCOME)은 반대부호 계정이므로 음수가 정상이다.
    CONSTRAINT balances_user_non_negative_ck
        CHECK (owner_type <> 'USER' OR balance >= 0)
);

-- 원장 불변성 강제: 기록된 분개는 수정·삭제할 수 없다.
-- 정정이 필요하면 ADJUSTMENT 로 반대 분개를 추가한다(역분개).
CREATE OR REPLACE FUNCTION ledger_forbid_mutation() RETURNS TRIGGER AS $$
BEGIN
    RAISE EXCEPTION 'ledger is append-only: % on % is forbidden', TG_OP, TG_TABLE_NAME
        USING ERRCODE = '23514';
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER journal_entries_append_only
    BEFORE UPDATE OR DELETE ON journal_entries
    FOR EACH ROW EXECUTE FUNCTION ledger_forbid_mutation();

CREATE TRIGGER journal_lines_append_only
    BEFORE UPDATE OR DELETE ON journal_lines
    FOR EACH ROW EXECUTE FUNCTION ledger_forbid_mutation();
