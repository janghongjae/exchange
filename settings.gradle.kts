rootProject.name = "exchange"

include("ledger")   // W1 — 복식부기 원장 (구현 완료)
include("engine")   // W2 — 매칭 엔진 (구현 완료)
include("wal")     // W4 — WAL·스냅샷 (구현 완료)
include("trading") // W3 — 엔진과 원장을 잇는 주문 처리
include("api")     // W3 — REST API
include("simulator") // W6 — 부하 생성과 성능 측정

// 추가 예정
// include("marketdata") — 외부 거래소 시세 수집
