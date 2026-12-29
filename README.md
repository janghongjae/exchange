# exchange

모의 거래소. 체결은 메모리에서 빠르게, 정합성은 원장에서 엄격하게 — 실제 거래소가 쓰는 구조를 따른다.

| | 처리량 | p50 | p99 |
|---|---|---|---|
| 매칭 엔진 단독 | 2.8M/s | 209 ns | 1.8 µs |
| 복구 (50만 명령 재생) | 2.1M/s | — | 237 ms 총 |
| 전체 스택 — 16스레드, 그룹 커밋 | **824/s** | 20.4 ms | 34.4 ms |
| 전체 스택 — 16스레드, 건마다 fsync | 286/s | 62.6 ms | 76.7 ms |
| 전체 스택 — 16스레드, 내구성 포기 | 798/s | 20.4 ms | 40.5 ms |

Apple M4 Pro / JDK 21 / PostgreSQL 17(컨테이너), closed loop, 단일 심볼.
전체 수치는 [docs/benchmarks.md](docs/benchmarks.md).

**읽는 법**: 매칭은 주문 하나의 0.001% 를 쓴다. 병목은 매칭이 아니었다.
측정이 가리킨 순서대로 두 번 고쳤다 —
**DB 왕복 30.7회 → 11.1회**([ADR-0011](docs/adr/0011-cutting-database-round-trips.md)),
그다음 **`fsync` 묶기**([ADR-0012](docs/adr/0012-group-commit.md)).
결과적으로 그룹 커밋 쪽이 **내구성을 포기한 경우와 같은 속도**가 되었다.
세 번째로 시도한 투영 스레드 병렬화는 **측정으로 기각했다** — 모든 체결이 수수료 계정을
공유해 이론적 상한이 1.36배였다([ADR-0013](docs/adr/0013-batching-instead-of-parallel-projection.md)).
무엇을 왜 그 순서로 고쳤는지는 [ADR-0010](docs/adr/0010-where-the-time-goes.md) 부터 읽으면 된다.

```
REST 주문 ─→ [엔진 스레드] ─→ WAL append (fsync) ─→ 매칭
                  │                                  │
                  │                        ┌─────────┴─────────┐
                  │                        ↓                   ↓
                  │                 체결 이벤트 스트림      오더북 델타
                  │                        ↓                   ↓
                  │              [투영 스레드] 순서 보장   [방송 스레드] WebSocket
                  │                        ↓
                  └── 주기적 스냅샷 ──▶  [원장] PostgreSQL 복식부기
                                        + 투영 체크포인트
```

## 현재 상태

| 모듈 | 내용 | 상태 |
|------|------|------|
| `ledger` | 복식부기 원장, 멱등 기록, 대사 | ✅ 구현 완료 |
| `engine` | 매칭 엔진 (오더북, price-time priority) | ✅ 구현 완료 |
| `wal` | WAL·스냅샷·복구 | ✅ 구현 완료 |
| `trading` | 엔진↔원장 연결, 주문 처리 | ✅ 구현 완료 |
| `api` | REST API + 시세 WebSocket | ✅ 구현 완료 |
| `simulator` | 부하 생성·성능 측정 | ✅ 구현 완료 |
| `marketdata` | 외부 시세 수집 | 예정 |
| `simulator` | 부하 생성, 불변식 러너 | 예정 |

## 원장이 보장하는 것

- **자산별 전 계정 잔고 합계 = 0** — 복식부기가 깨지면 즉시 드러난다
- **사용자 잔고는 음수가 될 수 없다** — 앱 선검증 + DB CHECK 제약, 이중 방어
- **같은 사건은 원장을 한 번만 움직인다** — `(ref_type, ref_id)` 유니크 제약
- **기록된 분개는 수정·삭제 불가** — DB 트리거가 막는다. 정정은 역분개로 한다
- **잔고 캐시 = 원장 도출값** — 대사가 상시 검증한다

## 매칭 엔진이 보장하는 것

- **결정론** — 엔진 안에 시계도 난수도 ID 생성기도 없다. 시각과 식별자는 전부 명령에 실려 들어온다.
  같은 명령 스트림은 언제 어디서 흘려도 같은 이벤트 스트림을 만든다. W4 의 WAL 재생 복구가 여기에 걸려 있다
- **가격-시간 우선순위** — 가격은 `TreeMap` 의 정렬이, 시간은 가격대별 FIFO 큐가 보장한다.
  "먼저 들어온 것을 먼저"라는 비교 로직이 코드에 없으므로 그 로직이 틀릴 일도 없다
- **체결가는 maker 가격** — 먼저 호가를 제시해 유동성을 공급한 쪽이 자기 가격을 보장받는다
- **수량 보존** — 체결 + 취소 + 잔량 = 최초 주문 수량. 무작위 8,000개 명령 스트림으로 검증한다
- **락 없음** — 심볼당 스레드 하나. 동시성 문제를 푸는 대신 생기지 않게 한다

전체 목록과 각각을 검증하는 테스트 위치는 [docs/invariants.md](docs/invariants.md) 에 있다.

## 설계 결정

- [ADR-0001](docs/adr/0001-single-threaded-matching-engine.md) — 매칭 엔진은 심볼당 단일 스레드
- [ADR-0002](docs/adr/0002-balances-as-derived-cache.md) — 잔고는 원본이 아니라 캐시
- [ADR-0003](docs/adr/0003-locked-funds-as-separate-accounts.md) — 잠긴 자금은 별도 계정
- [ADR-0004](docs/adr/0004-order-book-data-structure.md) — 호가창은 TreeMap + FIFO 큐
- [ADR-0005](docs/adr/0005-lock-funds-before-matching.md) — 자금을 먼저 잠그고, 정산은 멱등하게 재시도
- [ADR-0006](docs/adr/0006-ordered-event-projection.md) — 원장 반영은 전용 단일 스레드가 순서대로
- [ADR-0007](docs/adr/0007-write-ahead-log.md) — 명령을 WAL 에 먼저 적고, 재생으로 복구
- [ADR-0008](docs/adr/0008-snapshot-and-checkpoint.md) — 스냅샷으로 재생을 끊고, 체크포인트로 이중 반영을 막는다
- [ADR-0009](docs/adr/0009-market-data-feed.md) — 시세는 스냅샷 + 최종 상태 델타, 전용 번호로 유실 감지
- [ADR-0010](docs/adr/0010-where-the-time-goes.md) — 측정 결과: 병목은 매칭이 아니라 DB 왕복
- [ADR-0011](docs/adr/0011-cutting-database-round-trips.md) — DB 왕복 30.7회 → 11.1회, 처리량 2.6배
- [ADR-0012](docs/adr/0012-group-commit.md) — `fsync` 를 묶어 내구성 비용을 지웠다
- [ADR-0013](docs/adr/0013-batching-instead-of-parallel-projection.md) — 투영은 나누지 않고 묶는다 (병렬화 상한 1.36배)

## 실행

요구사항: JDK 21, Docker (통합 테스트가 Testcontainers 로 PostgreSQL 을 띄운다)

```bash
./gradlew test                  # 전체 130개 테스트
./gradlew :engine:test          # 매칭 엔진만 (Docker 불필요, 1초 이내)
./gradlew :ledger:test          # 원장만 (Testcontainers 로 PostgreSQL 기동)

docker compose up -d postgres   # 로컬 DB
./gradlew :api:bootRun          # http://localhost:8080

./gradlew :simulator:benchmark  # 성능 측정 → docs/benchmarks.md 갱신
```

### 한 번 굴려 보기

```bash
curl -XPOST localhost:8080/api/accounts/deposits -H 'X-User-Id: seller' \
  -H 'Content-Type: application/json' -d '{"asset":"BTC","amount":1,"reference":"d1"}'
curl -XPOST localhost:8080/api/accounts/deposits -H 'X-User-Id: buyer' \
  -H 'Content-Type: application/json' -d '{"asset":"KRW","amount":200000000,"reference":"d2"}'

# 1 BTC 를 1억에 매도 호가로 건다 (수량은 사토시, 가격은 원)
curl -XPOST localhost:8080/api/orders -H 'X-User-Id: seller' \
  -H 'Content-Type: application/json' \
  -d '{"clientOrderId":"s1","symbol":"KRW-BTC","side":"SELL","type":"LIMIT",
       "timeInForce":"GTC","price":100000000,"quantity":100000000}'

curl localhost:8080/api/market/KRW-BTC/depth

# 같은 가격에 매수 → 체결
curl -XPOST localhost:8080/api/orders -H 'X-User-Id: buyer' \
  -H 'Content-Type: application/json' \
  -d '{"clientOrderId":"b1","symbol":"KRW-BTC","side":"BUY","type":"LIMIT",
       "timeInForce":"GTC","price":100000000,"quantity":100000000}'

curl localhost:8080/api/accounts/balances -H 'X-User-Id: buyer'
```

같은 `clientOrderId` 로 다시 보내면 주문이 복제되는 대신 `"replay": true` 가 돌아온다.

`engine` 모듈은 Spring 을 비롯한 어떤 프레임워크에도 의존하지 않는다.
JVM 기동이나 컨테이너 없이 테스트가 끝나므로 매칭 로직을 밀리초 단위로 반복 검증할 수 있다.

테스트는 H2 가 아니라 운영과 같은 PostgreSQL 에서 돈다.
`NUMERIC(38,18)`, `ON CONFLICT`, `FOR UPDATE`, 트리거의 동작이 DB 마다 미묘하게 다르고,
정작 검증하려는 것이 바로 그 동작들이기 때문이다.

## 엔진 설계 요약

가격과 수량은 `long` 스케일드 정수다. `BigDecimal` 은 원장·API 경계에서만 쓴다.
객체 할당과 비교 비용이 체결 경로의 지연에 그대로 드러나기 때문이다.

```
price    = 기초자산 1단위당 기준자산 가격 × 10^priceScale
quantity = 기초자산 수량 × 10^quantityScale
체결대금  = price × quantity ÷ 10^quantityScale
```

KRW-BTC(priceScale=0, quantityScale=8) 에서 `price=100_000_000`(1억 원), `quantity=50_000_000`(0.5 BTC)
→ 체결대금 `50_000_000` KRW.

곱셈이 `long` 을 넘으면 `Math.multiplyExact` 가 즉시 던진다.
조용히 잘린 금액이 원장까지 흘러가는 것보다 그 자리에서 멈추는 편이 낫다.

## 실시간 시세

```
구독 → {"type":"subscribe","symbol":"KRW-BTC"}
     ← {"type":"snapshot","updateId":0,"bids":[...],"asks":[...]}
     ← {"type":"update","updateId":1,"changes":[...],"trades":[...]}
     ← {"type":"update","updateId":2,...}
```

- **델타는 증감이 아니라 최종 상태** — 수량 0 은 그 호가가 사라졌다는 뜻이다.
  증감으로 보내면 하나만 놓쳐도 영원히 어긋나지만, 최종 상태면 두 번 적용해도 결과가 같다
- **구독 등록을 방송 큐에 넣는다** — 스냅샷과 갱신 사이의 갭·중복이 구조적으로 생길 수 없다.
  실시간 피드에서 가장 틀리기 쉬운 지점이다
- **유실 감지용 번호를 따로 둔다** — 호가를 바꾸지 않은 명령(거절된 FOK 등)도 엔진 시퀀스는
  소비하므로, 시퀀스를 내보내면 구멍을 유실과 구별할 수 없다. 방송될 때만 1씩 오르는 번호를 쓴다
- **느린 구독자는 끊는다** — 한 명 때문에 나머지 모두의 시세가 밀리는 쪽이 훨씬 나쁘다
- **시세는 원장을 기다리지 않는다** — 체결은 엔진이 매칭한 순간 확정된다

```bash
# 구독해 보기 (websocat 등)
websocat ws://localhost:8080/ws/market
{"type":"subscribe","symbol":"KRW-BTC","levels":10}
```

## 죽었다 깨어나도 이어진다

```
1. 명령을 WAL 에 적는다 (fsync)   ← 엔진에 적용하기 전에
2. 엔진에 적용한다
3. 원장에 반영하고 체크포인트를 전진시킨다  ← 한 트랜잭션
4. 주기적으로 스냅샷을 뜨고 WAL 을 비운다    ← 반영이 따라온 뒤에만
```

- **적고 나서 죽으면** 재생이 다시 처리하고, **적기 전에 죽으면** 없었던 일이 된다.
  "응답은 줬는데 기록은 없는" 상태가 만들어지지 않는다
- **`fsync` 는 묶어서 한 번에** — 응답 전에 디스크에 있다는 약속은 그대로다.
  원장 반영도 시세 방송도 디스크 기록을 기다린다. 기다리지 않으면
  "원장은 움직였는데 WAL 에는 없는" 명령이 생긴다
- **재생해도 원장은 한 번만 움직인다** — 체크포인트 이하의 명령은 반영을 통째로 건너뛴다.
  원장 분개는 멱등이지만 체결 수량은 "더하기"라서, 이 장치가 없으면 수량이 두 배가 된다
- **스냅샷은 반영이 따라올 때까지 기다린다** — 먼저 비우면 아직 반영되지 않은 명령이
  WAL 에서 사라진다. 총액은 멀쩡해 보여서 교차 대사가 아니면 드러나지도 않는다
- **엔진이 결정론적이라 이게 전부 성립한다** — W2 에서 테스트로 못 박아 둔 성질이다

```bash
./gradlew :wal:test        # WAL·스냅샷 (Docker 불필요)
./gradlew :trading:test --tests '*CrashRecovery*'
```

## 주문 처리가 보장하는 것

```
1. 주문 레코드 생성      ← (user_id, client_order_id) 유니크로 중복 요청 차단
2. 원장에서 자금 잠금     ← 엔진보다 반드시 먼저
3. 매칭 엔진 투입
4. 이벤트를 원장·주문에 반영  ← 전용 단일 스레드가 시퀀스 순서대로
```

- **2번이 3번보다 먼저인 이유** — 체결은 되돌릴 수 없다. 상대방은 이미 자산을 받았기 때문이다.
  잠금만 되고 중단된 주문은 같은 `clientOrderId` 로 재시도하면 이어서 처리된다
- **보상 트랜잭션이 없다** — 모든 원장 기록이 멱등이라 실패하면 되돌리는 대신 다시 흘리면 된다.
  보상 로직은 그 자체로 버그가 나는 코드다
- **잠긴 돈은 반드시 풀린다** — 지정가 매수가 더 싸게 체결되면 차액이 남는데, 주문이 끝나는 순간 돌려준다.
  이걸 빠뜨리면 사용자 돈이 영원히 묶인다
- **반영 순서 = 엔진 처리 순서** — 체결보다 취소가 먼저 반영되면 정산 전 자금까지 풀려 버린다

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
| W2 | 오더북 + 매칭 엔진 (지정가/시장가/IOC/FOK, 부분체결) ✅ |
| W3 | 엔진↔원장 연결, 주문 API, `client_order_id` 멱등성 ✅ |
| W4 | WAL + 스냅샷 + 복구, 장애 주입 테스트 ✅ |
| W5 | WebSocket 실시간 피드 (스냅샷 + 델타 + 시퀀스), 유실 감지 ✅ |
| W6 | 부하테스트, 처리량·p99 지연 측정, 문서화 ✅ |
