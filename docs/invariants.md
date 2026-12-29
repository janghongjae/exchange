# 시스템 불변식

이 문서는 거래소가 **어떤 상황에서도 깨지지 않는다고 보장하는 명제**와,
그것을 실제로 검증하는 테스트의 위치를 짝지어 기록한다.
불변식이 하나 추가될 때마다 그것을 깨뜨리려는 테스트도 같이 추가한다.

| # | 불변식 | 강제 지점 | 검증 테스트 |
|---|--------|-----------|-------------|
| I1 | 모든 분개는 자산별로 차변 합 = 대변 합 | `JournalEntry` 생성자 | `JournalEntryTest` |
| I2 | 자산별 전 계정 잔고 합계 = 0 | I1 의 귀결 | `LedgerInvariantTest`, `ConcurrentLedgerTest` |
| I3 | 사용자 계정 잔고는 음수가 될 수 없다 | 앱 선검증 + DB `balances_user_non_negative_ck` | `LedgerInvariantTest` |
| I4 | 같은 `(ref_type, ref_id)` 는 원장을 한 번만 움직인다 | DB `journal_entries_ref_uq` | `LedgerIdempotencyTest` |
| I5 | 기록된 분개는 수정·삭제할 수 없다 | DB 트리거 `*_append_only` | `LedgerInvariantTest` |
| I6 | 잔고 캐시 = 원장에서 도출한 잔고 | 대사 배치 | `ReconciliationService`, 모든 통합 테스트 |
| I7 | 동시 이체가 몰려도 자금 총량은 보존된다 | account_id 오름차순 행 잠금 | `ConcurrentLedgerTest` |
| I8 | 금액은 자산이 허용하는 소수점 자릿수를 넘지 않는다 | `Money` 생성자 | `MoneyTest` |

## 매칭 엔진 (engine)

| # | 불변식 | 강제 지점 | 검증 테스트 |
|---|--------|-----------|-------------|
| E1 | 호가창은 교차한 채로 남지 않는다 (최우선 매수가 < 최우선 매도가) | 매칭 루프 | `EngineInvariantTest` |
| E2 | 체결 + 취소 + 잔량 = 최초 주문 수량 (수량 보존) | 매칭 루프 | `EngineInvariantTest` |
| E3 | 체결가는 taker 의 지정가를 위반하지 않는다 | `crosses()` | `EngineInvariantTest`, `MatchingEngineTest` |
| E4 | 체결가는 언제나 maker 의 가격이다 | `match()` | `MatchingEngineTest` |
| E5 | 같은 가격에서는 먼저 들어온 주문이 먼저 체결된다 | `PriceLevel` 의 FIFO 큐 | `MatchingEngineTest` |
| E6 | MARKET·IOC·FOK 주문은 호가창에 남지 않는다 | `place()` | `EngineInvariantTest`, `MatchingEngineTest` |
| E7 | FOK 는 전량 체결 불가 시 호가창을 전혀 건드리지 않는다 | 선검사 `fillableQuantity()` | `MatchingEngineTest` |
| E8 | 같은 명령 스트림은 같은 이벤트 스트림을 만든다 (결정론) | 엔진에 시계·난수·ID 생성기 없음 | `EngineDeterminismTest` |
| E9 | 명령 시퀀스가 되돌아가면 즉시 멈춘다 | `apply()` | `EngineDeterminismTest` |
| E10 | 체결대금 계산이 long 을 넘으면 조용히 잘리지 않고 터진다 | `Notional.notional()` | `NotionalTest` |

E8 은 W4 의 WAL 재생 복구 전체가 의존하는 성질이다.
엔진이 내부에서 시계를 한 번이라도 읽으면 이 테스트가 깨지도록 되어 있다.

## 주문 처리 (trading)

| # | 불변식 | 강제 지점 | 검증 테스트 |
|---|--------|-----------|-------------|
| T1 | 같은 `(user_id, client_order_id)` 는 주문을 하나만 만든다 | DB `orders_client_id_uq` | `OrderIdempotencyTest` |
| T2 | 자금이 잠기기 전에는 주문이 엔진에 들어가지 않는다 | `TradingService.place()` 의 순서 | `OrderLifecycleTest` |
| T3 | 주문이 끝나면 그 주문이 묶은 자금은 전부 풀린다 | `LedgerProjector.releaseResidual()` | `OrderLifecycleTest`, `NoFundsLeakTest` |
| T4 | 원장 반영 순서 = 엔진 처리 순서 | 전용 투영 스레드 1개 | `NoFundsLeakTest` |
| T5 | 체결로 소진한 잠금이 잠근 총액을 넘지 않는다 | DB `orders_locked_ck` | `NoFundsLeakTest` |
| T6 | 체결 수량이 주문 수량을 넘지 않는다 | DB `orders_filled_ck` | `NoFundsLeakTest` |
| T7 | 시스템 전체의 자산 총량이 변하지 않는다 | T3~T6 의 귀결 | `NoFundsLeakTest` |
| T8 | 체결된 매수 수량 = 체결된 매도 수량 | 엔진 E2 의 귀결 | `NoFundsLeakTest` |

T4 는 처음 구현에 실제로 없었고, `NoFundsLeakTest` 가 10회 중 4회 실패하는 형태로 드러났다.
자세한 경위는 [ADR-0006](adr/0006-ordered-event-projection.md) 에 있다.

## 영속성과 복구 (wal, trading)

| # | 불변식 | 강제 지점 | 검증 테스트 |
|---|--------|-----------|-------------|
| R1 | 명령은 엔진에 적용되기 전에 디스크에 적힌다 | `SymbolEngine.submit()` 의 순서 | `CrashRecoveryTest` |
| R2 | 찢어진 꼬리 레코드는 버리고 그 앞까지 살린다 | 길이 + CRC32 프레이밍 | `SymbolJournalTest` |
| R3 | 스냅샷에서 복원한 엔진 = 처음부터 재생한 엔진 | 엔진의 결정론(E8) | `SnapshotEquivalenceTest` |
| R4 | 스냅샷이 이미 담은 명령은 재생하지 않는다 | `SymbolJournal.recover()` | `SymbolJournalTest` |
| R5 | 스냅샷을 먼저 원자적으로 쓰고, 그다음 WAL 을 비운다 | `SymbolJournal.snapshot()` | `SymbolJournalTest` |
| R6 | 원장 반영이 따라오기 전에는 WAL 을 비우지 않는다 | 투영 스레드 배리어 | `FrequentSnapshotRecoveryTest` |
| R7 | 명령 하나의 반영 전체 + 체크포인트 전진이 원자적이다 | 단일 DB 트랜잭션 | `CrashRecoveryTest` |
| R8 | 체크포인트 이하의 명령은 재생 시 반영하지 않는다 | `LedgerProjector.project()` | `CrashRecoveryTest` |
| R9 | 트랜잭션은 건드릴 잔고 행을 시작 시 오름차순으로 전부 잠근다 | `lockBalances()` | `NoFundsLeakTest` |
| R10 | 엔진 호가창 잔량 = DB 의 열린 주문 잔량 | 교차 대사 | `TradingReconciliation` |
| R11 | 응답을 돌려주기 전에 그 명령은 디스크에 있다 | 그룹 커밋 `awaitDurable` | `GroupCommitSyncerTest`, `GroupCommitRecoveryTest` |
| R12 | 원장 반영·시세 방송은 디스크 기록 이후에만 일어난다 | 투영·방송 스레드의 내구성 대기 | `GroupCommitRecoveryTest` |
| R13 | `fsync` 실패를 성공으로 넘기지 않는다 | `GroupCommitSyncer` 가 대기자에게 전파 | `GroupCommitSyncerTest` |

R6·R8·R9 는 전부 구현 중에 실제로 터진 문제를 막는 장치다.
각각을 제거하면 해당 테스트가 실패하는 것을 변이로 확인했다.
경위는 [ADR-0007](adr/0007-write-ahead-log.md), [ADR-0008](adr/0008-snapshot-and-checkpoint.md) 에 있다.

## 실시간 시세 (marketdata, api)

| # | 불변식 | 강제 지점 | 검증 테스트 |
|---|--------|-----------|-------------|
| F1 | 델타만 적용해도 호가창이 엔진과 완전히 같아진다 | `OrderBook.drainChanges()` | `BookChangeTest` |
| F2 | 델타는 증감이 아니라 가격대의 최종 상태다 | `BookChange` | `BookChangeTest` |
| F3 | 같은 명령 스트림은 같은 델타 스트림을 만든다 | 변경 가격대를 정렬해 내보냄 | `BookChangeTest` |
| F4 | 스냅샷과 갱신 사이에 갭도 중복도 없다 | 구독 등록을 방송 큐에 넣음 | `MarketDataFeedTest` |
| F5 | 방송된 갱신마다 번호가 1씩 오른다 (유실 감지) | `SymbolEngine.publish()` | `MarketDataFeedTest` |
| F6 | 구독자 하나가 터져도 피드는 멈추지 않는다 | `SymbolFeed.deliver()` | `MarketDataFeedTest` |
| F7 | 클라이언트가 그린 호가창 = REST 조회 결과 | F1~F5 의 귀결 | `MarketDataWebSocketTest` |

F4 는 평소 변이로 잡히지 않는다. 틈이 몇 개의 명령어 폭이라 실제로 벌어지는 일이 드물기 때문이다.
그 틈을 5ms 로 넓히면 같은 테스트가 5회 중 5회 실패한다.
이 경로는 테스트보다 구조(큐 순서)가 안전을 보장하고 있다 —
[ADR-0009](adr/0009-market-data-feed.md) 에 적어 두었다.

## 왜 이렇게 적어 두는가

불변식을 문서로만 적어 두면 코드가 바뀔 때 조용히 거짓이 된다.
표의 모든 행에 실행 가능한 테스트가 달려 있으므로, 명제가 거짓이 되는 순간 빌드가 깨진다.

## 아직 보장하지 않는 것

정직하게 적어 둔다.

- **원장 기록 순서** — `journal_entries.id` 는 단조 증가하지만 커밋 순서와는 다를 수 있다.
  원장을 스트림으로 소비하려면 별도의 시퀀스 설계가 필요하다 (W3).
- **측정 환경 분리** — 클라이언트·서버·DB 가 같은 노트북에서 자원을 나눠 쓴다.
  처리량이 실행마다 482~835/s 로 흔들려 7% 수준의 변화를 신뢰하기 어렵다.
  DB 를 다른 기계로 옮기고 open loop 으로 주입해야 다음 최적화의 효과를 판단할 수 있다.
  **코드보다 이것이 먼저다** ([ADR-0013](adr/0013-batching-instead-of-parallel-projection.md)).
- **투영 스레드 병렬화** — 검토했고 **기각했다**. 모든 체결이 거래소 수수료 계정을 공유해
  이웃한 명령 쌍 중 26%만 독립적이고, 암달의 법칙 상한이 1.36배다.
  수수료 계정을 쪼개면 풀리지만 회계를 성능 때문에 비트는 셈이 된다.
- **분개 배치 INSERT** — 여러 분개의 journal_lines 를 한 번에 넣는 것.
  원장 API 를 배치로 바꿔야 하는데, 이득이 현재 측정 변동폭에 묻힐 가능성이 크다.
- **남은 DB 왕복** — 주문당 11.1회 중 약 0.9회는 이미 잠근 행을 다시 잠그는 것이다.
  투영기가 잠근 범위를 원장에 알려 주면 없앨 수 있지만 두 계층이 결합된다.
- **WAL 중간 손상 탐지** — 꼬리가 끊긴 것과 파일 중간이 손상된 것을 구별하지 못한다.
  버린 바이트 수를 보고하므로 운영에서 경보는 띄울 수 있지만, 자동 복구는 없다.
- **다중 프로세스** — 저널 파일에 잠금이 없다. 같은 디렉터리로 두 프로세스를 띄우면 WAL 이 섞인다.
- **시세 재전송 버퍼** — 구독자가 갱신을 놓치면 재구독해 스냅샷부터 다시 받아야 한다.
  최근 갱신을 버퍼에 들고 있다가 놓친 구간만 다시 보내는 방식은 아직 없다.
- **시세 구독 인증·제한** — 시세는 공개로 열어 두었다. 구독 수나 속도 제한이 없다.
- **외부 시세 연동** — 업비트 같은 실거래소 호가를 받아 호가창을 채우는 `marketdata` 모듈은 아직 없다.
- **스냅샷 중 엔진 정지** — 스냅샷을 뜨는 동안 엔진이 잠깐 멈춘다.
  운영이라면 상태를 복사해 배경에서 써야 한다.
- **자기 체결 방지(self-trade prevention)** — 같은 사용자의 매수·매도 주문끼리 체결될 수 있다.
  실거래소는 보통 둘 중 하나를 취소하거나 체결을 건너뛴다. 현재는 막지 않는다.
- **시장가 주문** — 엔진은 지원하지만 API 는 받지 않는다.
  시장가 매수는 가격 상한이 없어 잠글 금액을 정할 수 없다. 수량 대신 "쓸 금액"을 받는 입력 형태가 필요하다.
- **틱 사이즈·최소 주문 수량** — 호가 단위 검증이 없다. 1원 단위 호가도 받아들인다.
- **인증·인가** — 사용자 식별이 `X-User-Id` 헤더다. 토큰 검증도 API 키 서명도 없다.
- **소수점 18자리 자산** — `price × quantity` 가 `long` 을 넘겨 체결대금 계산이 터진다.
  ETH 를 상장하지 못하는 이유이며, 자산 스케일 정책을 정리해야 한다.
- **출금의 외부 정합성** — 게이트웨이 계정은 외부 입출금의 반대편일 뿐,
  실제 외부 시스템과의 대사는 범위 밖이다.
