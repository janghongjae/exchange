package com.exchange.api.web;

import com.exchange.ledger.domain.InsufficientFundsException;
import com.exchange.trading.application.OrderValidationException;
import com.exchange.trading.application.TradingService;
import com.exchange.trading.domain.SymbolRegistry;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** 도메인 예외를 HTTP 상태로 옮긴다. 도메인 쪽이 HTTP 를 모르게 하기 위한 경계다. */
@RestControllerAdvice
public class ApiExceptionHandler {

    @ExceptionHandler(OrderValidationException.class)
    public ResponseEntity<OrderDtos.ErrorResponse> onValidation(OrderValidationException e) {
        return ResponseEntity.badRequest()
                .body(new OrderDtos.ErrorResponse(e.reason().name(), e.getMessage()));
    }

    @ExceptionHandler(SymbolRegistry.UnknownSymbolException.class)
    public ResponseEntity<OrderDtos.ErrorResponse> onUnknownSymbol(SymbolRegistry.UnknownSymbolException e) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(new OrderDtos.ErrorResponse("UNKNOWN_SYMBOL", e.getMessage()));
    }

    @ExceptionHandler(TradingService.OrderNotFoundException.class)
    public ResponseEntity<OrderDtos.ErrorResponse> onOrderNotFound(TradingService.OrderNotFoundException e) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(new OrderDtos.ErrorResponse("ORDER_NOT_FOUND", e.getMessage()));
    }

    @ExceptionHandler(InsufficientFundsException.class)
    public ResponseEntity<OrderDtos.ErrorResponse> onInsufficientFunds(InsufficientFundsException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new OrderDtos.ErrorResponse("INSUFFICIENT_FUNDS", e.getMessage()));
    }
}
