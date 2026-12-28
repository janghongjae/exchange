package com.exchange.trading.application;

import java.time.Instant;
import java.util.concurrent.TimeUnit;

/**
 * 엔진의 시각 표현(epoch 마이크로초)과 {@link Instant} 사이의 변환.
 * <p>
 * 엔진 명령이 시각을 들고 다니는 덕분에, 재생할 때도 원래와 <b>같은 시각</b>으로 원장에 적힌다.
 * 재생 시점의 현재 시각을 쓰면 같은 명령이 다른 분개를 만들어 결정론이 깨진다.
 */
public final class Timestamps {

    private Timestamps() {
    }

    public static long toMicros(Instant instant) {
        return TimeUnit.SECONDS.toMicros(instant.getEpochSecond())
                + TimeUnit.NANOSECONDS.toMicros(instant.getNano());
    }

    public static Instant toInstant(long micros) {
        return Instant.EPOCH.plus(micros, java.time.temporal.ChronoUnit.MICROS);
    }
}
