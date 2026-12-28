package com.exchange.trading.application;

import com.exchange.engine.BookDepth;
import com.exchange.trading.domain.SymbolRegistry;
import com.exchange.trading.domain.TradingSymbol;
import com.exchange.trading.port.OrderRecord;
import com.exchange.trading.port.OrderRepository;

import java.util.List;

/**
 * 매칭 엔진과 주문 저장소의 교차 대사.
 * <p>
 * 원장 안쪽 정합성은 {@code ReconciliationService} 가 본다.
 * 여기서 보는 것은 그 바깥의 질문이다 — <b>메모리에 있는 호가창과 DB 에 적힌 주문이 같은 이야기를 하는가.</b>
 * <p>
 * 둘이 어긋나는 가장 흔한 원인은 엔진 이벤트가 원장·주문에 반영되지 못한 채 사라진 것이다.
 * 예를 들어 스냅샷이 WAL 을 비우기 전에 반영이 따라오지 못했다면,
 * 엔진은 "체결되어 사라진 주문"으로 알고 DB 는 "아직 열려 있는 주문"으로 안다.
 * 총액은 멀쩡해 보이므로 이 대사가 아니면 드러나지 않는다.
 * <p>
 * 운영에서는 주기적으로 돌리고, clean 이 아니면 거래를 멈추고 알람을 띄운다.
 */
public final class TradingReconciliation {

    private final SymbolRegistry symbols;
    private final EngineRegistry engines;
    private final OrderRepository orders;

    public TradingReconciliation(SymbolRegistry symbols, EngineRegistry engines, OrderRepository orders) {
        this.symbols = symbols;
        this.engines = engines;
        this.orders = orders;
    }

    public List<Report> verifyAll() {
        return symbols.all().stream().map(symbol -> verify(symbol.id())).toList();
    }

    public Report verify(String symbolId) {
        TradingSymbol symbol = symbols.require(symbolId);
        SymbolEngine engine = engines.require(symbol.id());

        BookDepth depth = engine.depth(Integer.MAX_VALUE);
        long engineQuantity = depth.bids().stream().mapToLong(BookDepth.Level::quantity).sum()
                + depth.asks().stream().mapToLong(BookDepth.Level::quantity).sum();

        List<OrderRecord> resting = orders.findResting(symbol.id());
        long storeQuantity = resting.stream().mapToLong(OrderRecord::remainingQuantity).sum();

        return new Report(symbol.id(), engineQuantity, engine.restingOrderCount(),
                storeQuantity, resting.size());
    }

    /**
     * @param engineQuantity 엔진 호가창에 남아 있는 총 잔량
     * @param storeQuantity  DB 가 "아직 열려 있다"고 보는 주문들의 총 잔량
     */
    public record Report(String symbolId,
                         long engineQuantity, int engineOrderCount,
                         long storeQuantity, int storeOrderCount) {

        public boolean isClean() {
            return engineQuantity == storeQuantity && engineOrderCount == storeOrderCount;
        }

        public String describe() {
            if (isClean()) {
                return "%s 교차 대사 정상 (주문 %d건, 잔량 %d)".formatted(symbolId, engineOrderCount, engineQuantity);
            }
            return "%s 교차 대사 실패 — 엔진: 주문 %d건·잔량 %d, 저장소: 주문 %d건·잔량 %d"
                    .formatted(symbolId, engineOrderCount, engineQuantity, storeOrderCount, storeQuantity);
        }
    }
}
