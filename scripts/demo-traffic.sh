#!/usr/bin/env bash
# 데모용 주문 흐름 생성기.
#
# 중간가 주변의 좁은 띠에서 무작위로 주문을 낸다. 쌓이는 주문과 체결되는 주문이 섞여야
# 호가창이 살아 있는 것처럼 보인다. 가끔 큰 주문을 넣어 여러 호가를 한 번에 쓸어 담는다.
#
#   ./scripts/demo-traffic.sh [초]        기본 60초
set -euo pipefail

HOST="${HOST:-http://localhost:8080}"
SYMBOL="${SYMBOL:-KRW-BTC}"
DURATION="${1:-60}"
MID=100000000          # 1억 원
TICK=100000            # 10만 원
USERS=(alice bob carol dave erin frank)

post() { curl -sS -XPOST "$HOST$1" -H "X-User-Id: $2" -H 'Content-Type: application/json' -d "$3" -o /dev/null; }

echo "입금 중..."
for u in "${USERS[@]}"; do
  post /api/accounts/deposits "$u" "{\"asset\":\"KRW\",\"amount\":50000000000,\"reference\":\"seed-krw-$u\"}"
  post /api/accounts/deposits "$u" "{\"asset\":\"BTC\",\"amount\":500,\"reference\":\"seed-btc-$u\"}"
done

echo "${DURATION}초 동안 주문을 흘립니다 → $HOST/demo.html"
n=0
end=$(( $(date +%s) + DURATION ))
while [ "$(date +%s)" -lt "$end" ]; do
  n=$((n + 1))
  user=${USERS[$((RANDOM % ${#USERS[@]}))]}
  [ $((RANDOM % 2)) -eq 0 ] && side=BUY || side=SELL

  # 4번 중 3번은 자기 쪽에 쌓이도록(매수는 중간가 아래, 매도는 위), 1번은 넘어가 체결되도록.
  # 전부 교차시키면 한쪽 호가가 계속 비어 호가창이 반쪽만 보인다.
  if [ $((RANDOM % 4)) -eq 0 ]; then
    cross=1
  else
    cross=0
  fi
  if [ "$side" = "BUY" ]; then
    [ $cross -eq 1 ] && offset=$(( (RANDOM % 5) + 1 )) || offset=$(( -((RANDOM % 12) + 1) ))
  else
    [ $cross -eq 1 ] && offset=$(( -((RANDOM % 5) + 1) )) || offset=$(( (RANDOM % 12) + 1 ))
  fi
  price=$(( MID + offset * TICK ))

  # 대부분 0.01~0.3 BTC, 12번에 한 번은 1~2 BTC 로 여러 호가를 쓸어 담는다
  if [ $((n % 12)) -eq 0 ]; then
    qty=$(( (RANDOM % 100000000) + 100000000 ))
  else
    qty=$(( (RANDOM % 30000000) + 1000000 ))
  fi

  post /api/orders "$user" "{\"clientOrderId\":\"d-$$-$n\",\"symbol\":\"$SYMBOL\",\"side\":\"$side\",\"type\":\"LIMIT\",\"timeInForce\":\"GTC\",\"price\":$price,\"quantity\":$qty}" || true
  sleep 0.1
done
echo "주문 $n 건 전송 완료"
