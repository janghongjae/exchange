package com.exchange.wal;

import com.exchange.engine.Command;
import com.exchange.engine.EngineSnapshot;

import java.util.List;
import java.util.Optional;

/**
 * 디스크에서 읽어 낸 복구 재료.
 *
 * @param snapshot        스냅샷. 없으면 처음부터 재생한다.
 * @param commands        스냅샷 이후 재생해야 할 명령들
 * @param discardedTailBytes 꼬리에서 버린 바이트 수. 0 보다 크면 마지막 쓰기가 중간에 끊겼다는 뜻이다.
 */
public record RecoveredState(EngineSnapshot snapshot, List<Command> commands, long discardedTailBytes) {

    public RecoveredState {
        commands = List.copyOf(commands);
    }

    public Optional<EngineSnapshot> findSnapshot() {
        return Optional.ofNullable(snapshot);
    }

    /** 이 상태가 반영한 마지막 시퀀스. */
    public long lastSequence() {
        if (!commands.isEmpty()) {
            return commands.getLast().sequence();
        }
        return snapshot == null ? 0L : snapshot.lastSequence();
    }

    public String describe() {
        return "스냅샷 %s, 재생 명령 %d건%s".formatted(
                snapshot == null ? "없음" : "시퀀스 " + snapshot.lastSequence(),
                commands.size(),
                discardedTailBytes > 0 ? ", 끊긴 꼬리 %d바이트 버림".formatted(discardedTailBytes) : "");
    }
}
