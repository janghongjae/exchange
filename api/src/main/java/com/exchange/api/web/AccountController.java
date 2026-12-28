package com.exchange.api.web;

import com.exchange.ledger.domain.Assets;
import com.exchange.ledger.domain.Money;
import com.exchange.trading.application.AccountService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.util.List;

/** 잔고와 입금. */
@RestController
@RequestMapping("/api/accounts")
public class AccountController {

    private final AccountService accounts;

    public AccountController(AccountService accounts) {
        this.accounts = accounts;
    }

    @GetMapping("/balances")
    public List<BalanceResponse> balances(@RequestHeader("X-User-Id") String userId) {
        return accounts.balances(userId).stream().map(BalanceResponse::of).toList();
    }

    /**
     * 입금. 외부 입출금 게이트웨이를 대신하는 자리다.
     * <p>
     * {@code reference} 가 외부 입금 건의 식별자 역할을 하므로 같은 값으로 재호출해도 한 번만 반영된다.
     */
    @PostMapping("/deposits")
    public BalanceResponse deposit(@RequestHeader("X-User-Id") String userId,
                                   @RequestBody DepositRequest request) {
        Money amount = new Money(Assets.of(request.asset()), request.amount());
        Money available = accounts.deposit(userId, amount, request.reference());
        return new BalanceResponse(request.asset(), available.amount(), BigDecimal.ZERO);
    }

    public record DepositRequest(String asset, BigDecimal amount, String reference) {
    }

    public record BalanceResponse(String asset, BigDecimal available, BigDecimal locked) {

        static BalanceResponse of(AccountService.AssetBalance balance) {
            return new BalanceResponse(balance.asset().code(),
                    balance.available().amount(), balance.locked().amount());
        }
    }
}
