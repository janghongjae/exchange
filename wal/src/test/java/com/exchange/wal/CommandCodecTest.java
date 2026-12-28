package com.exchange.wal;

import com.exchange.engine.Command;
import com.exchange.engine.RandomCommandStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CommandCodecTest {

    @Test
    @DisplayName("어떤 명령이든 바이트로 갔다가 그대로 돌아온다")
    void roundTripsEveryCommandShape() {
        List<Command> commands = new RandomCommandStream(99L).generate(2_000);

        for (Command command : commands) {
            assertThat(CommandCodec.decode(CommandCodec.encode(command))).isEqualTo(command);
        }
    }

    @Test
    @DisplayName("인코딩은 결정론적이다 — 같은 명령은 언제나 같은 바이트가 된다")
    void encodingIsDeterministic() {
        Command command = new RandomCommandStream(7L).generate(1).getFirst();

        assertThat(CommandCodec.encode(command)).isEqualTo(CommandCodec.encode(command));
    }

    @Test
    @DisplayName("모르는 버전의 레코드는 조용히 넘기지 않고 거부한다")
    void rejectsUnknownVersion() {
        byte[] payload = CommandCodec.encode(new RandomCommandStream(1L).generate(1).getFirst());
        payload[0] = 99;

        assertThatThrownBy(() -> CommandCodec.decode(payload))
                .isInstanceOf(WalException.class)
                .hasMessageContaining("버전");
    }

    @Test
    @DisplayName("모르는 명령 유형도 거부한다")
    void rejectsUnknownCommandType() {
        byte[] payload = CommandCodec.encode(new RandomCommandStream(1L).generate(1).getFirst());
        payload[1] = 77;

        assertThatThrownBy(() -> CommandCodec.decode(payload))
                .isInstanceOf(WalException.class);
    }
}
