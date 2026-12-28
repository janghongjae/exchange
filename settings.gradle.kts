rootProject.name = "exchange"

include("ledger")   // W1 — 복식부기 원장 (구현 완료)
include("engine")   // W2 — 매칭 엔진 (구현 완료)
include("wal")     // W4 — WAL·스냅샷 (구현 완료)
include("trading") // W3 — 엔진과 원장을 잇는 주문 처리
include("api")     // W3 — REST API

// W5~ 추가 예정
// include("marketdata") — 외부 시세 수집
// include("simulator")  — 부하 생성 + 불변식 러너
