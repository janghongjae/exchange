package com.exchange.api.web;

import com.exchange.trading.application.PlaceOrderCommand;
import com.exchange.trading.application.TradingService;
import com.exchange.trading.port.OrderRecord;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 주문 API.
 * <p>
 * 사용자 식별은 {@code X-User-Id} 헤더로 받는다. 인증·인가는 이 프로젝트의 범위 밖이다.
 * 실제 서비스라면 이 자리에 토큰 검증과 API 키 서명 확인이 들어간다.
 */
@RestController
@RequestMapping("/api/orders")
public class OrderController {

    private final TradingService trading;

    public OrderController(TradingService trading) {
        this.trading = trading;
    }

    /**
     * 주문을 접수한다.
     * <p>
     * 같은 {@code clientOrderId} 로 다시 호출해도 주문은 하나만 생긴다.
     * 응답의 {@code replay} 가 true 면 이번 호출이 아무것도 바꾸지 않았다는 뜻이다.
     */
    @PostMapping
    public OrderDtos.OrderResponse place(@RequestHeader("X-User-Id") String userId,
                                         @RequestBody OrderDtos.PlaceOrderRequest request) {
        return OrderDtos.OrderResponse.of(trading.place(new PlaceOrderCommand(
                request.clientOrderId(), userId, request.symbol(),
                request.side(), request.type(), request.timeInForce(),
                request.price(), request.quantity())));
    }

    @DeleteMapping("/{orderId}")
    public OrderDtos.OrderResponse cancel(@RequestHeader("X-User-Id") String userId,
                                          @PathVariable long orderId) {
        return OrderDtos.OrderResponse.of(trading.cancel(userId, orderId));
    }

    @GetMapping("/{orderId}")
    public ResponseEntity<OrderDtos.OrderResponse> get(@RequestHeader("X-User-Id") String userId,
                                                       @PathVariable long orderId) {
        OrderRecord order = trading.order(userId, orderId);
        return ResponseEntity.ok(OrderDtos.OrderResponse.of(order, false));
    }

    @GetMapping
    public List<OrderDtos.OrderResponse> list(@RequestHeader("X-User-Id") String userId) {
        return trading.orders(userId).stream()
                .map(order -> OrderDtos.OrderResponse.of(order, false))
                .toList();
    }
}
