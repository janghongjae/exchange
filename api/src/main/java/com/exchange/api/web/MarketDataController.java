package com.exchange.api.web;

import com.exchange.engine.BookDepth;
import com.exchange.trading.application.TradingService;
import com.exchange.trading.domain.TradingSymbol;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** 시세 조회. W5 에서 같은 표현을 WebSocket 으로 실시간 전송한다. */
@RestController
@RequestMapping("/api/market")
public class MarketDataController {

    private static final int MAX_DEPTH_LEVELS = 100;

    private final TradingService trading;

    public MarketDataController(TradingService trading) {
        this.trading = trading;
    }

    @GetMapping("/symbols")
    public List<SymbolResponse> symbols() {
        return trading.symbols().all().stream().map(SymbolResponse::of).toList();
    }

    @GetMapping("/{symbol}/depth")
    public BookDepth depth(@PathVariable String symbol,
                           @RequestParam(defaultValue = "20") int levels) {
        return trading.depth(symbol, Math.clamp(levels, 1, MAX_DEPTH_LEVELS));
    }

    public record SymbolResponse(String symbol, String base, String quote,
                                 int priceScale, int quantityScale,
                                 int makerFeeBps, int takerFeeBps) {

        static SymbolResponse of(TradingSymbol symbol) {
            return new SymbolResponse(symbol.id(), symbol.base().code(), symbol.quote().code(),
                    symbol.engine().priceScale(), symbol.engine().quantityScale(),
                    symbol.fees().makerBps(), symbol.fees().takerBps());
        }
    }
}
