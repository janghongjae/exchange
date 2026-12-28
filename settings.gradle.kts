rootProject.name = "exchange"

include("ledger")   // W1 — 복식부기 원장 (구현 완료)
include("engine")   // W2 — 매칭 엔진 (스켈레톤)

// W3~ 추가 예정
// include("api")        — REST + WebSocket
// include("marketdata") — 외부 시세 수집
// include("simulator")  — 부하 생성 + 불변식 러너
