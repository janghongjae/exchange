# exchange

모의 거래소. 체결은 메모리에서 빠르게, 정합성은 원장에서 엄격하게 — 실제 거래소가 쓰는 구조를 따른다.

```
REST 주문 ─→ [명령 큐] ─→ WAL append (seq 부여)
                              │
                              ↓
                   [매칭 엔진] 심볼당 단일 스레드, 인메모리, 락 없음
                              │
                 ┌────────────┴────────────┐
                 ↓                         ↓
        체결 이벤트 스트림            오더북 델타
                 ↓                         ↓
        [원장] PostgreSQL 복식부기   WebSocket 브로드캐스트
```

## 현재 상태

| 모듈 | 내용 | 상태 |
|------|------|------|
| `ledger` | 복식부기 원장, 멱등 기록, 대사 | ✅ 구현 완료 |
| `engine` | 매칭 엔진 (오더북, price-time priority) | 설계 확정, 구현 예정 |
| `api` | REST + WebSocket | 예정 |
| `marketdata` | 외부 시세 수집 | 예정 |
| `simulator` | 부하 생성, 불변식 러너 | 예정 |

## 원장이 보장하는 것

- **자산별 전 계정 잔고 합계 = 0** — 복식부기가 깨지면 즉시 드러난다
- **사용자 잔고는 음수가 될 수 없다** — 앱 선검증 + DB CHECK 제약, 이중 방어
- **같은 사건은 원장을 한 번만 움직인다** — `(ref_type, ref_id)` 유니크 제약
- **기록된 분개는 수정·삭제 불가** — DB 트리거가 막는다. 정정은 역분개로 한다
- **잔고 캐시 = 원장 도출값** — 대사가 상시 검증한다

전체 목록과 각각을 검증하는 테스트 위치는 [docs/invariants.md](docs/invariants.md) 에 있다.

## 설계 결정

- [ADR-0001](docs/adr/0001-single-threaded-matching-engine.md) — 매칭 엔진은 심볼당 단일 스레드
- [ADR-0002](docs/adr/0002-balances-as-derived-cache.md) — 잔고는 원본이 아니라 캐시
- [ADR-0003](docs/adr/0003-locked-funds-as-separate-accounts.md) — 잠긴 자금은 별도 계정

## 실행

요구사항: JDK 21, Docker (통합 테스트가 Testcontainers 로 PostgreSQL 을 띄운다)

```bash
./gradlew test                  # 전체 테스트
./gradlew :ledger:test          # 원장만
docker compose up -d postgres   # 수동 확인용 로컬 DB
```

테스트는 H2 가 아니라 운영과 같은 PostgreSQL 에서 돈다.
`NUMERIC(38,18)`, `ON CONFLICT`, `FOR UPDATE`, 트리거의 동작이 DB 마다 미묘하게 다르고,
정작 검증하려는 것이 바로 그 동작들이기 때문이다.

## 원장 설계 요약

잔고의 정의는 테이블의 숫자가 아니라 이 식이다.

```sql
잔고 = SUM(DEBIT) - SUM(CREDIT)
```

사용자 자산 계정은 차변으로 늘고, 게이트웨이·수수료 계정은 대변으로 는다.
그래서 자산별 전 계정 합계는 항상 0이 된다.

| 사건 | 차변 | 대변 |
|------|------|------|
| 입금 | `USER:u1:KRW:AVAILABLE` | `SYSTEM:GATEWAY:KRW` |
| 매수 주문 접수 | `USER:u1:KRW:LOCKED` | `USER:u1:KRW:AVAILABLE` |
| 체결 (기초자산) | `USER:buyer:BTC:AVAILABLE` | `USER:seller:BTC:LOCKED` |
| 체결 (기준자산) | `USER:seller:KRW:AVAILABLE` | `USER:buyer:KRW:LOCKED` |
| 수수료 | `SYSTEM:FEE_INCOME:KRW` | `USER:seller:KRW:AVAILABLE` |

체결의 자산 이동과 수수료는 **하나의 분개**로 묶인다.
자산만 넘어가고 수수료가 빠지지 않은 중간 상태가 원장에 존재할 수 없다.

### 동시성

`JdbcLedgerRepository` 는 관여하는 잔고 행을 **account_id 오름차순**으로 `FOR UPDATE` 잠근다.
잠금 순서가 전역으로 고정되므로 순환 대기가 만들어질 수 없고, 교착은 설계상 발생하지 않는다.
`ConcurrentLedgerTest` 가 16 스레드로 이 성질을 검증한다.

## 로드맵

| 주차 | 내용 |
|------|------|
| W1 | 복식부기 원장 ✅ |
| W2 | 오더북 + 매칭 엔진 (지정가/시장가/IOC/FOK, 부분체결) |
| W3 | 엔진↔원장 연결, 주문 API, `client_order_id` 멱등성 |
| W4 | WAL + 스냅샷 + 복구, 장애 주입 테스트 |
| W5 | WebSocket 실시간 피드 (스냅샷 + 델타 + 시퀀스), 유실 복구 |
| W6 | 부하테스트, 처리량·p99 지연 측정, 문서화 |
