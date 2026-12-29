# exchange — 모의 암호화폐/증권 거래소

[![Java](https://img.shields.io/badge/Java-21-007396?logo=openjdk&logoColor=white)](https://openjdk.org/projects/jdk/21/)
[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.5-6DB33F?logo=springboot&logoColor=white)](https://spring.io/projects/spring-boot)
[![PostgreSQL](https://img.shields.io/badge/PostgreSQL-17-4169E1?logo=postgresql&logoColor=white)](https://www.postgresql.org/)
![Tests](https://img.shields.io/badge/tests-130%20passed-brightgreen)
[![ADR](https://img.shields.io/badge/ADR-13%EA%B1%B4-informational)](docs/adr)

주문 접수부터 매칭·정산·시세 방송·장애 복구까지, 거래소 백엔드의 핵심 경로를 직접 구현했습니다.
"돌아가는 것"이 아니라 **돈이 틀리지 않는 것**을 목표로 만들었습니다.

> **https://github.com/janghongjae/exchange**

`Gradle 9` `Testcontainers` `JDBC(직접 SQL)` `HdrHistogram`

![실시간 호가창](docs/media/orderbook-live.gif)

실제로 돌아가는 화면입니다. 몇 초마다 **6~12 BTC짜리 주문이 반대편 호가 서너 단계를
한 번에 쓸어 담습니다** — 체결 목록에 가격이 계단처럼 찍히는 구간이 그것입니다.
(초록은 매수가 매도벽을, 빨강은 매도가 매수벽을 먹은 체결)

브라우저는 WebSocket으로 **스냅샷을 한 번 받고, 그 뒤로는 바뀐 가격대만** 이어 붙여
호가창을 그립니다. 서버가 매번 호가창 전체를 보내지 않습니다.
`./gradlew :api:bootRun` 후 [`/demo.html`](api/src/main/resources/static/demo.html) 에서
직접 확인할 수 있습니다.

| | |
|---|---|
| 코드 | main 6,200줄 / test 5,200줄 (125개 파일, 6개 모듈) |
| 테스트 | **130개** — 단위·통합·동시성·장애주입·성능 |
| 설계 기록 | [ADR 13건](docs/adr) — 결정과 **기각한 결정**까지 |
| 기간 | 2026-12 (6단계로 나누어 커밋 9개) |

---

## 성능

| | 처리량 | p50 | p99 |
|---|---|---|---|
| 매칭 엔진 단독 | 3.0M/s | 209 ns | 1.6 µs |
| 장애 복구 (50만 명령 재생) | 2.0M/s | — | 255 ms 총 |
| **전체 스택** (DB·WAL 포함, 16스레드) | **763/s** | 21.7 ms | 40.8 ms |
| 참고: 내구성을 포기했을 때 | 799/s | 20.3 ms | 40.2 ms |

> Apple M4 Pro / JDK 21 / PostgreSQL 17(컨테이너), closed loop, 단일 심볼.
> `./gradlew :simulator:benchmark` 로 재현 가능하며, 전체 수치는 [docs/benchmarks.md](docs/benchmarks.md).

**처음에는 255/s였습니다.** 아래 "측정이 결정을 바꾼 세 번"의 과정을 거쳐 3배가 되었습니다.

마지막 두 줄을 같이 봐야 합니다. 내구성을 지키는 쪽(763/s)과 포기한 쪽(799/s)이
**구별되지 않습니다.** 주문마다 `fsync`를 걸면서도 걸지 않은 것과 같은 속도라는 뜻입니다.
다만 두 값 모두 실행마다 760~830/s로 흔들리므로, 이 차이를 "같다"고 말할 수는 있어도
어느 쪽이 빠르다고 말할 수는 없습니다 — 그래서 [여기서 최적화를 멈췄습니다](docs/adr/0013-batching-instead-of-parallel-projection.md).

---

## 이 프로젝트가 다루는 문제

거래소 백엔드가 어려운 이유는 기능이 많아서가 아니라, **되돌릴 수 없는 일을 다루기 때문**입니다.
체결은 취소할 수 없고, 사라진 돈은 복구되지 않으며, 틀린 잔고는 조용히 쌓입니다.

| 문제 | 어떻게 풀었는가 |
|------|----------------|
| 돈이 틀리면 안 된다 | 복식부기 원장. 잔고는 `SUM(차변) - SUM(대변)`으로 **도출**되고, 테이블 값은 캐시일 뿐 |
| 과거를 조작할 수 없어야 한다 | 원장 append-only. DB 트리거가 UPDATE·DELETE를 차단, 정정은 역분개로 |
| 재시도가 주문을 복제하면 안 된다 | `client_order_id` 유니크 + 모든 원장 기록이 멱등. 보상 트랜잭션 코드가 없음 |
| 동시 주문에 교착·누수가 없어야 한다 | 잔고 행을 전역 고정 순서로 잠금. 매칭은 심볼당 단일 스레드로 **동시성 자체를 제거** |
| 죽어도 이어져야 한다 | WAL에 먼저 적고 재생해 복구. 엔진이 결정론적이라 성립 |
| 시세가 어긋나면 안 된다 | 스냅샷 + 최종상태 델타 + 유실 감지 번호 |

각 항목이 보장하는 명제와 그것을 검증하는 테스트는 [docs/invariants.md](docs/invariants.md)에
**46개 불변식 ↔ 테스트** 대응표로 정리했습니다.

---

## 테스트가 잡은 실제 버그 3개

이 프로젝트에서 가장 설명하고 싶은 부분입니다. 셋 다 **설계로 고쳤고**, 경위를 ADR에 남겼습니다.

**① 동시 재시도가 잠긴 자금을 풀어버림**
엔진의 `DUPLICATE_ORDER_ID` 거절을 "주문 실패"로 해석해 잠금을 해제했는데, 그 주문은 호가창에
멀쩡히 살아 있었습니다. **주문은 있고 돈은 없는** 상태. 거절 사유별로 처리를 분리해 해결.

**② 원장 반영 순서 역전** → [ADR-0006](docs/adr/0006-ordered-event-projection.md)
호출 스레드가 직접 반영하다 보니 체결(seq 10)보다 취소(seq 11)가 먼저 반영되는 경우가 있었고,
그러면 아직 정산 안 된 자금까지 풀려 **돈이 두 번 나갔습니다**.
간헐적이라 지나칠 뻔했는데 수치로 확인했습니다 — 수정 전 **10회 중 4회 실패 → 수정 후 15회 연속 통과**.

**③ 트랜잭션 확대로 인한 교착** → [ADR-0008](docs/adr/0008-snapshot-and-checkpoint.md)
"잔고 행을 오름차순으로 잠근다"는 규칙이 **분개 하나 안에서만** 유효했습니다.
여러 분개를 한 트랜잭션에 묶자 누적 잠금 순서가 깨져 deadlock. 규칙을 트랜잭션 단위로 끌어올려 해결.

---

## 측정이 결정을 바꾼 세 번

성능 작업은 전부 **측정 → 병목 지목 → 수정 → 재측정 → 다음 병목** 순서로 진행했고,
그 과정에서 애초의 계획이 세 번 뒤집혔습니다.

**① "엔진을 빠르게" → 하지 않기로** → [ADR-0010](docs/adr/0010-where-the-time-goes.md)
5주간 매칭 경로 최적화를 전제로 설계했는데, 재어 보니 매칭은 209 ns, 주문 하나는 16 ms였습니다.
**엔진이 전체의 0.001%.** 설계가 "충분히 빠르다"는 점에서는 맞았고, 동시에 **그 빠르기가
지금은 쓸모없다**는 것도 증명됐습니다. 그래서 엔진은 더 손대지 않았습니다.

**② 그룹 커밋 3순위 → 1순위** → [ADR-0011](docs/adr/0011-cutting-database-round-trips.md), [ADR-0012](docs/adr/0012-group-commit.md)
먼저 DB 왕복을 30.7회 → 11.1회로 줄였습니다(배치 INSERT, `RETURNING`, 잠금 일괄화).
그러자 숨어 있던 `fsync` 벽이 드러났고 — 스레드를 늘려도 처리량이 안 오르고 지연만 4배 —
3순위였던 그룹 커밋이 1순위가 됐습니다. 결과: 289 → 763/s(같은 16스레드 조건).

**③ 투영 스레드 병렬화 → 측정으로 기각** → [ADR-0013](docs/adr/0013-batching-instead-of-parallel-projection.md)
다음 작업으로 적어 뒀던 병렬화를, **먼저 가능한지 쟀습니다.**
모든 체결이 거래소 수수료 계정을 공유해 이웃한 명령 쌍 중 26%만 독립적이었고,
암달의 법칙 상한이 **1.36배**였습니다. 복잡도 대비 수지가 안 맞아 기각하고,
대신 배치 투영으로 방향을 틀었습니다.

> 그리고 **여기서 멈췄습니다.** 처리량이 실행마다 482~835/s로 흔들려
> 7% 수준의 변화를 신뢰할 수 없었습니다. 다음은 코드가 아니라 **측정 환경 분리**입니다.

---

## 구조

```
REST 주문 ─→ [엔진 스레드] ─→ WAL (그룹 커밋) ─→ 매칭
                  │                                │
                  │                      ┌─────────┴─────────┐
                  │                      ↓                   ↓
                  │               체결 이벤트              호가 델타
                  │                      ↓                   ↓
                  │            [투영 스레드] 순서보장   [방송 스레드] WebSocket
                  │                      ↓
                  └── 주기적 스냅샷 ──▶ [원장] PostgreSQL 복식부기 + 체크포인트
```

심볼 하나당 스레드가 셋입니다. 각 단계가 단일 스레드라 **순서가 구조로 보장**되고,
어느 것도 매칭을 막지 않습니다.

| 모듈 | 역할 | 특징 |
|------|------|------|
| `engine` | 매칭 엔진, 오더북 | **의존성 0** — 프레임워크 없이 1초 안에 테스트 |
| `ledger` | 복식부기 원장, 대사 | JPA 대신 명시적 SQL |
| `wal` | WAL·스냅샷·복구 | CRC 프레이밍, 찢어진 꼬리 감지 |
| `trading` | 엔진↔원장 연결, 주문 처리 | 멱등성·순서·내구성의 접합부 |
| `api` | REST + 시세 WebSocket | Spring Boot |
| `simulator` | 부하 생성·성능 측정 | HdrHistogram, DB 왕복 계수기 |

---

## 검증 방식

| 방법 | 내용 |
|------|------|
| **불변식 테스트** | "총액은 변하지 않는다", "잠긴 돈은 반드시 풀린다" 같은 명제를 직접 검증 |
| **무작위 스트림** | 시드 고정 명령 8,000개를 흘리며 매 명령마다 호가창·수량·잔고 전수 비교 |
| **동시성 테스트** | 16스레드가 같은 계정을 동시에 때려도 총액 보존·음수 없음·대사 일치 |
| **장애 주입** | 프로세스를 급사시킨 뒤 복구해 엔진과 DB가 같은 이야기를 하는지 확인 |
| **변이 테스트** | 안전장치를 하나씩 제거해 **테스트가 실제로 잡는지** 역검증 |
| **실제 PostgreSQL** | H2를 쓰지 않음. `NUMERIC(38,18)`·`ON CONFLICT`·`FOR UPDATE`·트리거가 검증 대상이므로 |

변이 테스트로 **잡히지 않은 것도 기록했습니다** — 구독 경계 레이스는 틈이 몇 개의 명령어
폭이라 평소 재현되지 않고, 틈을 5 ms로 넓히면 5회 중 5회 실패합니다.
그 경로의 안전은 테스트가 아니라 구조(큐 순서)가 보장하고 있다고 [ADR-0009](docs/adr/0009-market-data-feed.md)에 적었습니다.

---

## 실행

JDK 21과 Docker만 있으면 됩니다.

```bash
git clone https://github.com/janghongjae/exchange.git
cd exchange

./gradlew test                  # 전체 130개
./gradlew :engine:test          # 매칭 엔진만 — Docker 불필요, 1초 이내
./gradlew :simulator:benchmark  # 성능 측정 → docs/benchmarks.md 갱신

docker compose up -d postgres
./gradlew :api:bootRun          # http://localhost:8080 (API 문서: /swagger-ui.html)
./scripts/demo-traffic.sh 60    # 주문을 흘려 호가창을 움직인다 → /demo.html
./scripts/demo-sweep.sh 60      # 대량 주문으로 여러 호가를 쓸어 담는다
```

<details>
<summary>주문 넣어보기 (curl)</summary>

```bash
curl -XPOST localhost:8080/api/accounts/deposits -H 'X-User-Id: seller' \
  -H 'Content-Type: application/json' -d '{"asset":"BTC","amount":1,"reference":"d1"}'
curl -XPOST localhost:8080/api/accounts/deposits -H 'X-User-Id: buyer' \
  -H 'Content-Type: application/json' -d '{"asset":"KRW","amount":200000000,"reference":"d2"}'

# 1 BTC 를 1억에 매도 (수량은 사토시, 가격은 원)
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

같은 `clientOrderId`로 다시 보내면 주문이 복제되는 대신 `"replay": true`가 돌아옵니다.
</details>

<details>
<summary>시세 구독 (WebSocket)</summary>

```
→ {"type":"subscribe","symbol":"KRW-BTC","levels":10}
← {"type":"snapshot","updateId":0,"bids":[...],"asks":[...]}
← {"type":"update","updateId":1,"changes":[...],"trades":[...]}
```

`updateId`가 건너뛰면 갱신을 놓친 것이므로 재구독해야 합니다.
델타는 증감이 아니라 **가격대의 최종 상태**라, 같은 델타를 두 번 적용해도 결과가 같습니다.
</details>

---

## 의도적으로 하지 않은 것

제한 사항을 숨기지 않고 [docs/invariants.md](docs/invariants.md)에 "아직 보장하지 않는 것"으로
정리했습니다. 주요 항목:

- **인증·인가** — 사용자 식별이 `X-User-Id` 헤더입니다. 실제 서비스라면 토큰 검증과 API 키 서명이 들어갈 자리
- **시장가 주문** — 엔진은 지원하지만 API는 받지 않습니다. 시장가 매수는 가격 상한이 없어
  잠글 금액을 정할 수 없고, 수량 대신 "쓸 금액"을 받는 입력 형태가 필요합니다
- **자기 체결 방지** — 같은 사용자의 매수·매도가 체결될 수 있습니다
- **다중 프로세스** — 저널 파일에 잠금이 없어 단일 프로세스 전제입니다
- **틱 사이즈·최소 주문 수량** — 호가 단위 검증이 없습니다

---

## 더 읽을거리

| 문서 | 내용 |
|------|------|
| [docs/api.md](docs/api.md) | API 레퍼런스 — 엔드포인트, 요청/응답, 오류 코드, WebSocket 프로토콜 |
| [docs/operations.md](docs/operations.md) | 운영 매뉴얼 — 설정값, 감시 항목, 장애 대응, 하면 안 되는 것 |
| [docs/adr](docs/adr) | 설계 결정 13건. **왜 그렇게 했는지와 무엇을 포기했는지** |
| [docs/invariants.md](docs/invariants.md) | 보장하는 불변식 46개 ↔ 검증 테스트 대응표 |
| [docs/benchmarks.md](docs/benchmarks.md) | 성능 측정 전체 수치 (자동 생성) |

실행 중에는 `/swagger-ui.html` 에서 API 를 직접 호출해 볼 수 있다.

커밋 9개가 개발 순서 그대로 남아 있습니다 — 복식부기 원장 → 매칭 엔진 → 엔진·원장 연결 →
WAL 복구 → 실시간 시세 → 성능 측정 → 최적화 3회.
각 커밋 메시지에 그 단계에서 내린 결정과 발견한 문제를 적었습니다.
