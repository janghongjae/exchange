package com.exchange.simulator;

import com.exchange.engine.Command;
import com.exchange.engine.OrderType;
import com.exchange.engine.Side;
import com.exchange.engine.TimeInForce;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * 측정용 주문 흐름 생성기.
 * <p>
 * 한쪽으로 치우친 흐름은 성능을 왜곡한다. 전부 호가에 쌓이기만 하면 체결 경로를 재지 못하고,
 * 전부 체결되면 호가창이 늘 비어 있어 탐색 비용이 드러나지 않는다.
 * 그래서 중간가 주변의 좁은 띠에서 가격을 뽑아, 쌓이는 주문과 체결되는 주문이 섞이게 한다.
 * <p>
 * 시드를 고정하므로 같은 흐름을 몇 번이고 다시 흘릴 수 있다.
 * 측정값이 흔들릴 때 입력이 아니라 환경 탓임을 구분할 수 있어야 한다.
 */
public final class OrderFlowGenerator {

    private static final String[] USERS = { "u0", "u1", "u2", "u3", "u4", "u5", "u6", "u7" };

    private final Random random;
    private final long midPrice;
    private final long tickSize;
    private final int bandTicks;
    private final long baseQuantity;
    private final int cancelPercent;

    private final List<Long> restingOrderIds = new ArrayList<>();

    private long sequence;
    private long orderId;
    private long timestamp = 1_800_000_000_000_000L;

    public OrderFlowGenerator(long seed) {
        this(seed, 100_000_000L, 100_000L, 20, 1_000_000L, 10);
    }

    public OrderFlowGenerator(long seed, long midPrice, long tickSize, int bandTicks,
                              long baseQuantity, int cancelPercent) {
        this.random = new Random(seed);
        this.midPrice = midPrice;
        this.tickSize = tickSize;
        this.bandTicks = bandTicks;
        this.baseQuantity = baseQuantity;
        this.cancelPercent = cancelPercent;
    }

    public List<Command> generate(int count) {
        List<Command> commands = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            commands.add(next());
        }
        return commands;
    }

    private Command next() {
        if (random.nextInt(100) < cancelPercent && !restingOrderIds.isEmpty()) {
            int index = random.nextInt(restingOrderIds.size());
            long target = restingOrderIds.remove(index);
            // 주인을 모르므로 전부 같은 사용자로 둔다. 취소 경로의 비용만 재면 된다.
            return new Command.CancelOrder(++sequence, timestamp++, target, ownerOf(target));
        }

        Side side = random.nextBoolean() ? Side.BUY : Side.SELL;
        long price = midPrice + (long) (random.nextInt(2 * bandTicks + 1) - bandTicks) * tickSize;
        long quantity = baseQuantity * (1 + random.nextInt(10));

        long id = ++orderId;
        restingOrderIds.add(id);
        return new Command.PlaceOrder(++sequence, timestamp++, id, "c-" + id, ownerOf(id),
                side, OrderType.LIMIT, TimeInForce.GTC, price, quantity);
    }

    /**
     * 주문 한 건의 의도. 엔진 명령이 아니라 "무엇을 주문할지"만 담는다.
     * <p>
     * 전체 스택을 잴 때는 주문 id 와 시퀀스를 시스템이 발급하므로 명령을 미리 만들 수 없다.
     * 가격·수량 분포는 한 곳에서만 정의하기 위해 이 형태를 따로 둔다.
     */
    public record OrderIntent(String userId, Side side, long price, long quantity) {
    }

    /** 주문 의도만 뽑는다. 취소는 호출자가 실제 주문 id 를 알아야 하므로 여기서 만들지 않는다. */
    public List<OrderIntent> generateIntents(int count) {
        List<OrderIntent> intents = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            Side side = random.nextBoolean() ? Side.BUY : Side.SELL;
            long price = midPrice + (long) (random.nextInt(2 * bandTicks + 1) - bandTicks) * tickSize;
            long quantity = baseQuantity * (1 + random.nextInt(10));
            intents.add(new OrderIntent(USERS[random.nextInt(USERS.length)], side, price, quantity));
        }
        return intents;
    }

    /** 주문 id 로부터 결정론적으로 사용자를 고른다. 생성기가 상태를 더 들고 있을 필요가 없다. */
    private static String ownerOf(long orderId) {
        return USERS[(int) (orderId % USERS.length)];
    }

    public static String[] users() {
        return USERS.clone();
    }
}
