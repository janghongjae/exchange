#!/usr/bin/env bash
# 대량 체결 데모.
#
# 두 가지 흐름을 동시에 돌린다.
#   배경 — 양쪽 호가를 꾸준히 쌓는 작은 주문 (교차하지 않음)
#   전경 — 몇 초마다 큰 주문을 넣어 여러 호가 단계를 한 번에 쓸어 담는다
#
#   ./scripts/demo-sweep.sh [초]
set -euo pipefail

HOST="${HOST:-http://localhost:8080}"
SYMBOL="${SYMBOL:-KRW-BTC}"
DURATION="${1:-60}"
MID=100000000
TICK=100000
USERS=(alice bob carol dave erin frank)
ONE_BTC=100000000

post() { curl -sS -XPOST "$HOST$1" -H "X-User-Id: $2" -H 'Content-Type: application/json' -d "$3" -o /dev/null || true; }

order() { # user side price qty tag
  post /api/orders "$1" "{\"clientOrderId\":\"$5\",\"symbol\":\"$SYMBOL\",\"side\":\"$2\",\"type\":\"LIMIT\",\"timeInForce\":\"GTC\",\"price\":$3,\"quantity\":$4}"
}

echo "입금 중..."
for u in "${USERS[@]}"; do
  post /api/accounts/deposits "$u" "{\"asset\":\"KRW\",\"amount\":500000000000,\"reference\":\"sweep-krw-$u\"}"
  post /api/accounts/deposits "$u" "{\"asset\":\"BTC\",\"amount\":5000,\"reference\":\"sweep-btc-$u\"}"
done

end=$(( $(date +%s) + DURATION ))

# 배경: 호가를 쌓는다. 자기 쪽에만 내므로 교차하지 않는다.
(
  n=0
  while [ "$(date +%s)" -lt "$end" ]; do
    n=$((n + 1))
    u=${USERS[$((RANDOM % ${#USERS[@]}))]}
    [ $((RANDOM % 2)) -eq 0 ] && side=BUY || side=SELL
    tick=$(( (RANDOM % 11) + 1 ))
    [ "$side" = "BUY" ] && price=$(( MID - tick * TICK )) || price=$(( MID + tick * TICK ))
    qty=$(( (RANDOM % 250000000) + 50000000 ))  # 0.5 ~ 3.0 BTC
    order "$u" "$side" "$price" "$qty" "bg-$$-$n"
    sleep 0.07
  done
) &
BG=$!

# 전경: 4초마다 반대편 여러 단계를 한 번에 쓸어 담는 큰 주문
(
  m=0
  sleep 2
  while [ "$(date +%s)" -lt "$end" ]; do
    m=$((m + 1))
    u=${USERS[$((RANDOM % ${#USERS[@]}))]}
    [ $((m % 2)) -eq 0 ] && side=BUY || side=SELL
    # 지정가를 반대편 끝까지 열어 여러 단계를 먹게 한다
    [ "$side" = "BUY" ] && price=$(( MID + 12 * TICK )) || price=$(( MID - 12 * TICK ))
    qty=$(( (RANDOM % 7) * ONE_BTC + 6 * ONE_BTC ))   # 6 ~ 12 BTC — 서너 단계를 한 번에 먹는다
    echo "  쓸어담기 #$m: $side $(( qty / ONE_BTC )) BTC"
    order "$u" "$side" "$price" "$qty" "sweep-$$-$m"
    sleep 4   # 다시 쌓일 시간을 준다. 더 자주 치면 한쪽 호가가 고갈된다.
  done
) &
FG=$!

wait $BG $FG 2>/dev/null || true
echo "완료"
