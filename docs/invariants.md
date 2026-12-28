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

## 왜 이렇게 적어 두는가

불변식을 문서로만 적어 두면 코드가 바뀔 때 조용히 거짓이 된다.
표의 모든 행에 실행 가능한 테스트가 달려 있으므로, 명제가 거짓이 되는 순간 빌드가 깨진다.

## 아직 보장하지 않는 것

정직하게 적어 둔다.

- **원장 기록 순서** — `journal_entries.id` 는 단조 증가하지만 커밋 순서와는 다를 수 있다.
  원장을 스트림으로 소비하려면 별도의 시퀀스 설계가 필요하다 (W3).
- **매칭 엔진과 원장의 교차 대사** — 현재 대사는 원장 내부 정합성만 본다.
  엔진의 체결과 원장을 맞춰 보는 대사는 둘을 연결한 뒤에 추가한다 (W4).
- **자기 체결 방지(self-trade prevention)** — 같은 사용자의 매수·매도 주문끼리 체결될 수 있다.
  실거래소는 보통 둘 중 하나를 취소하거나 체결을 건너뛴다. 현재는 막지 않는다.
- **주문당 자금 검증** — 엔진은 잔고를 모른다. 돈이 없는 주문도 그대로 받는다.
  잠금은 원장이 담당하므로, 주문 접수 전에 원장에서 잠그는 흐름을 W3 에서 연결한다.
- **틱 사이즈·최소 주문 수량** — 호가 단위 검증이 없다. 1원 단위 호가도 받아들인다.
- **출금의 외부 정합성** — 게이트웨이 계정은 외부 입출금의 반대편일 뿐,
  실제 외부 시스템과의 대사는 범위 밖이다.
