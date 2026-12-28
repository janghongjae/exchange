package com.exchange.engine;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * 재현 가능한 무작위 명령 스트림.
 * <p>
 * 시드를 고정했으므로 "무작위"지만 매 실행 같은 스트림이 나온다.
 * 테스트가 간헐적으로만 깨지는 상황(flaky)을 만들지 않으면서도 손으로 못 떠올릴 조합을 훑는다.
 */
public final class RandomCommandStream {

    private static final String[] USERS = { "alice", "bob", "carol", "dave" };
    private static final long MIN_PRICE = 95_000_000L;
    private static final long PRICE_RANGE = 10_000_000L;

    private final Random random;
    private final Commands commands = new Commands();
    /** 아직 호가창에 남아 있을 법한 주문: orderId -> userId */
    private final List<long[]> restingHints = new ArrayList<>();
    private final List<String> restingOwners = new ArrayList<>();

    public RandomCommandStream(long seed) {
        this.random = new Random(seed);
    }

    public List<Command> generate(int count) {
        List<Command> stream = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            stream.add(next());
        }
        return stream;
    }

    private Command next() {
        int roll = random.nextInt(100);
        if (roll < 8 && !restingHints.isEmpty()) {
            int index = random.nextInt(restingHints.size());
            long orderId = restingHints.remove(index)[0];
            String owner = restingOwners.remove(index);
            // 10% 는 일부러 주인이 아닌 사용자로 취소를 시도한다
            String requester = random.nextInt(10) == 0 ? USERS[random.nextInt(USERS.length)] : owner;
            return commands.cancel(requester, orderId);
        }

        String user = USERS[random.nextInt(USERS.length)];
        Side side = random.nextBoolean() ? Side.BUY : Side.SELL;
        long quantity = (random.nextInt(20) + 1) * (Commands.ONE_BTC / 10);

        if (roll < 18) {
            return commands.market(user, side, quantity);
        }

        long price = MIN_PRICE + (long) random.nextInt((int) (PRICE_RANGE / 100_000L)) * 100_000L;
        TimeInForce tif;
        if (roll < 26) {
            tif = TimeInForce.IOC;
        } else if (roll < 32) {
            tif = TimeInForce.FOK;
        } else {
            tif = TimeInForce.GTC;
        }

        Command.PlaceOrder order = commands.limit(user, side, price, quantity, tif);
        if (tif == TimeInForce.GTC) {
            restingHints.add(new long[] { order.orderId() });
            restingOwners.add(user);
        }
        return order;
    }
}
