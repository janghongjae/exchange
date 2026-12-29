# API 레퍼런스

기본 주소는 `http://localhost:8080` 이다.

사용자 식별은 `X-User-Id` 헤더로 한다. **인증·인가는 구현 범위 밖이다** —
실제 서비스라면 이 자리에 토큰 검증과 API 키 서명 확인이 들어간다.

실행 중이라면 [`/swagger-ui.html`](http://localhost:8080/swagger-ui.html) 에서 직접 호출해 볼 수 있고,
기계가 읽을 스펙은 `/v3/api-docs` 에 있다.

## 수량과 가격의 표현

모든 수량·가격은 **스케일드 정수**다. 소수점을 쓰지 않는다.

```
price    = 기준자산 가격 × 10^priceScale
quantity = 기초자산 수량 × 10^quantityScale
```

`KRW-BTC` 는 `priceScale=0`, `quantityScale=8` 이므로

| 사람이 읽는 값 | API 값 |
|---|---|
| 1억 원 | `price: 100000000` |
| 1 BTC | `quantity: 100000000` (1억 사토시) |
| 0.5 BTC | `quantity: 50000000` |

스케일은 `GET /api/market/symbols` 로 확인한다.

**예외가 있다.** 주문의 `price`·`quantity`·`filledQuantity` 만 스케일드 정수이고,
**원장에서 온 금액은 소수 그대로다.**

| 소수로 오가는 필드 | 예 |
|---|---|
| 입금 `amount` | `1.5` |
| 잔고 `available` · `locked` | `5402.19674727` (BTC), `549788947789` (KRW) |
| 주문의 `lockedTotal` · `lockedRemaining` | `0.5` (BTC 매도), `50000000` (KRW 매수) |

주문 수량은 엔진이 다루는 값이라 정수이고, 잠금 금액은 원장이 다루는 값이라 소수다.
두 세계의 표현이 다른 지점이며, 변환은 서버가 한 곳에서만 수행한다([ADR-0004](adr/0004-order-book-data-structure.md) 와 `TradingSymbol`).

---

## 주문

### `POST /api/orders` — 주문 접수

```http
POST /api/orders
X-User-Id: alice
Content-Type: application/json

{
  "clientOrderId": "my-order-1",
  "symbol": "KRW-BTC",
  "side": "BUY",
  "type": "LIMIT",
  "timeInForce": "GTC",
  "price": 100000000,
  "quantity": 50000000
}
```

| 필드 | 설명 |
|------|------|
| `clientOrderId` | 호출자가 정하는 요청 식별자. **같은 값으로 다시 보내면 주문이 복제되지 않는다** |
| `side` | `BUY` \| `SELL` |
| `type` | `LIMIT` 만 지원. `MARKET` 은 400 으로 거절된다(아래 참조) |
| `timeInForce` | `GTC` 잔량을 호가창에 남김 · `IOC` 즉시 체결 가능한 만큼만 · `FOK` 전량 아니면 거절 |

**응답 200**

```json
{
  "orderId": 42,
  "clientOrderId": "my-order-1",
  "symbol": "KRW-BTC",
  "side": "BUY",
  "type": "LIMIT",
  "timeInForce": "GTC",
  "price": 100000000,
  "quantity": 50000000,
  "filledQuantity": 0,
  "status": "OPEN",
  "rejectReason": null,
  "lockedTotal": 50000000,
  "lockedRemaining": 50000000,
  "replay": false
}
```

| 필드 | 설명 |
|------|------|
| `status` | `NEW` · `OPEN` · `PARTIALLY_FILLED` · `FILLED` · `CANCELED` · `REJECTED` |
| `rejectReason` | 거절 시에만. `INSUFFICIENT_FUNDS` · `INVALID_QUANTITY` · `INVALID_PRICE` · `UNSUPPORTED_ORDER_TYPE` · `ENGINE_REJECTED` |
| `lockedTotal` | 접수 시 묶어 둔 자금. **소수 표기**(원장 금액) |
| `lockedRemaining` | 아직 묶여 있는 자금. 주문이 끝나면 0 이 된다 |
| `replay` | **true 면 이번 호출이 아무것도 바꾸지 않았다.** 같은 `clientOrderId` 가 이미 처리된 경우 |

> 응답이 돌아온 시점에는 **WAL 기록과 원장 반영이 모두 끝나 있다.**
> `status`, `filledQuantity`, 잔고가 전부 확정된 값이다.

### `DELETE /api/orders/{orderId}` — 주문 취소

주문과 같은 형태로 응답한다. 이미 종료된 주문이면 `replay: true` 와 함께 현재 상태를 돌려준다.
남아 있던 잠금 자금은 취소와 동시에 풀린다.

### `GET /api/orders/{orderId}` · `GET /api/orders`

자기 주문만 조회된다. 남의 주문은 존재 여부도 알려 주지 않고 404 다.
목록은 최근 100건까지.

---

## 시세

### `GET /api/market/symbols`

```json
[{ "symbol": "KRW-BTC", "base": "BTC", "quote": "KRW",
   "priceScale": 0, "quantityScale": 8, "makerFeeBps": 5, "takerFeeBps": 10 }]
```

수수료는 베이시스 포인트(1bp = 0.01%)다. **받는 자산에서 뗀다** —
매수자는 기초자산에서, 매도자는 기준자산에서.

### `GET /api/market/{symbol}/depth?levels=20`

```json
{
  "bids": [{ "price": 99900000, "quantity": 150000000, "orderCount": 3 }],
  "asks": [{ "price": 100100000, "quantity": 80000000, "orderCount": 1 }]
}
```

매수는 높은 가격부터, 매도는 낮은 가격부터. `levels` 는 1~100.

---

## 계좌

### `POST /api/accounts/deposits` — 입금

외부 입출금 게이트웨이를 대신하는 자리다.

```json
{ "asset": "KRW", "amount": 200000000, "reference": "deposit-1" }
```

`reference` 가 외부 입금 건의 식별자 역할을 하므로 **같은 값으로 재호출해도 한 번만 반영된다.**

### `GET /api/accounts/balances`

```json
[{ "asset": "BTC", "available": 5402.19674727, "locked": 56.68122688 },
 { "asset": "KRW", "available": 549788947789, "locked": 4514731673 }]
```

금액은 **소수 그대로**다. 주문의 `quantity` 처럼 스케일드 정수가 아니다.

`locked` 는 미체결 주문에 묶인 금액이다. 원장에서는 별도 계정으로 관리한다([ADR-0003](adr/0003-locked-funds-as-separate-accounts.md)).

---

## 시세 WebSocket

```
ws://localhost:8080/ws/market
```

**구독**

```json
{ "type": "subscribe", "symbol": "KRW-BTC", "levels": 20 }
```

**스냅샷** (구독 직후 1회)

```json
{ "type": "snapshot", "symbol": "KRW-BTC", "updateId": 0, "sequence": 120,
  "bids": [...], "asks": [...] }
```

**갱신**

```json
{ "type": "update", "symbol": "KRW-BTC", "updateId": 1, "sequence": 121,
  "changes": [{ "side": "BUY", "price": 99900000, "quantity": 0, "orderCount": 0 }],
  "trades": [{ "tradeId": 7, "price": 100000000, "quantity": 50000000,
               "takerSide": "BUY", "timestamp": 1800000000000000 }] }
```

클라이언트가 지켜야 할 것 두 가지.

- **`updateId` 는 1씩 증가한다.** 스냅샷의 `updateId + 1` 부터 받아야 하고,
  번호가 건너뛰면 갱신을 놓친 것이므로 호가창을 버리고 재구독해야 한다.
  `sequence`(엔진 시퀀스)는 진단용이며 연속이 아니다 — 호가를 바꾸지 않은 명령은 방송되지 않는다.
- **`changes` 는 증감이 아니라 그 가격대의 최종 상태다.** `quantity: 0` 은 호가 소멸을 뜻한다.
  같은 갱신을 두 번 적용해도 결과가 같다.

**해지**: `{ "type": "unsubscribe", "symbol": "KRW-BTC" }`

전송 버퍼가 차면 그 세션은 끊긴다. 한 구독자 때문에 나머지 전체의 시세가 밀리는 쪽이 더 나쁘기 때문이다([ADR-0009](adr/0009-market-data-feed.md)).

구현 예시는 [`demo.html`](../api/src/main/resources/static/demo.html) 에 있다.

---

## 오류

```json
{ "error": "UNKNOWN_SYMBOL", "message": "알 수 없는 심볼입니다: KRW-DOGE" }
```

WebSocket 오류는 여기에 `"type": "error"` 가 더 붙는다.

| 상태 | `error` | 발생 조건 |
|------|---------|-----------|
| 400 | `INVALID_QUANTITY` | 수량이 0 이하거나, 체결대금이 기준자산 최소 단위보다 작음 |
| 400 | `INVALID_PRICE` | 가격이 0 이하 |
| 400 | `UNSUPPORTED_ORDER_TYPE` | 시장가 주문 |
| 404 | `UNKNOWN_SYMBOL` | 상장되지 않은 심볼 |
| 404 | `ORDER_NOT_FOUND` | 없는 주문이거나 **남의 주문** |
| 409 | `INSUFFICIENT_FUNDS` | 잔고 부족 (보통은 200 + `status: REJECTED` 로 응답된다) |

> **잔고 부족은 대개 오류가 아니다.** 주문 레코드는 만들어지고
> `status: "REJECTED"`, `rejectReason: "INSUFFICIENT_FUNDS"` 로 200 이 돌아온다.
> 409 는 입금처럼 주문 경로 밖에서 잔고가 모자란 경우다.

## 지원하지 않는 것

- **시장가 주문** — 엔진은 지원하지만 API 는 받지 않는다. 시장가 매수는 가격 상한이 없어
  잠글 금액을 정할 수 없고, 수량 대신 "쓸 금액"을 받는 입력 형태가 필요하다
- **출금** — 원장에는 `WITHDRAWAL` 분개가 있지만 API 는 열지 않았다
- **자기 체결 방지** — 같은 사용자의 매수·매도가 체결될 수 있다
- **틱 사이즈·최소 주문 수량** — 호가 단위 검증이 없다
- **속도 제한** — 주문·구독 모두 제한이 없다
