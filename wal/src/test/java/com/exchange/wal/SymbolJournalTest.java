package com.exchange.wal;

import com.exchange.engine.Command;
import com.exchange.engine.Commands;
import com.exchange.engine.EngineEvent;
import com.exchange.engine.MatchingEngine;
import com.exchange.engine.RandomCommandStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** WAL 과 스냅샷이 실제로 상태를 되살리는지, 그리고 깨진 꼬리를 안전하게 버리는지 확인한다. */
class SymbolJournalTest {

    private static final String SYMBOL = "KRW-BTC";

    @TempDir
    Path directory;

    private SymbolJournal open() {
        return SymbolJournal.open(directory, SYMBOL, SyncPolicy.ALWAYS);
    }

    @Test
    @DisplayName("기록한 명령은 다시 열었을 때 순서 그대로 나온다")
    void recoversAppendedCommandsInOrder() {
        List<Command> commands = new RandomCommandStream(11L).generate(500);

        try (SymbolJournal journal = open()) {
            commands.forEach(journal::append);
        }

        try (SymbolJournal reopened = open()) {
            RecoveredState state = reopened.recover();
            assertThat(state.findSnapshot()).isEmpty();
            assertThat(state.commands()).isEqualTo(commands);
            assertThat(state.discardedTailBytes()).isZero();
        }
    }

    @Test
    @DisplayName("빈 저널에서 복구하면 아무것도 없다")
    void recoveringEmptyJournalYieldsNothing() {
        try (SymbolJournal journal = open()) {
            RecoveredState state = journal.recover();
            assertThat(state.commands()).isEmpty();
            assertThat(state.findSnapshot()).isEmpty();
            assertThat(state.lastSequence()).isZero();
        }
    }

    @Test
    @DisplayName("쓰다가 죽어 끊긴 마지막 레코드는 버리고 그 앞까지 살린다")
    void discardsTornTailRecord() throws IOException {
        List<Command> commands = new RandomCommandStream(22L).generate(50);
        try (SymbolJournal journal = open()) {
            commands.forEach(journal::append);
        }

        // 쓰는 도중 전원이 나간 상황: 마지막 레코드의 뒷부분이 잘려 있다
        Path walPath = directory.resolve(SYMBOL + ".wal");
        long size = Files.size(walPath);
        truncate(walPath, size - 6);

        try (SymbolJournal journal = open()) {
            RecoveredState state = journal.recover();

            assertThat(state.commands()).isEqualTo(commands.subList(0, commands.size() - 1));
            assertThat(state.discardedTailBytes())
                    .as("버린 바이트를 보고해야 운영에서 경보를 띄울 수 있다")
                    .isPositive();
        }
    }

    @Test
    @DisplayName("내용이 변조된 레코드는 CRC 가 걸러 낸다")
    void detectsCorruptedRecordByChecksum() throws IOException {
        List<Command> commands = new RandomCommandStream(33L).generate(20);
        try (SymbolJournal journal = open()) {
            commands.forEach(journal::append);
        }

        // 마지막 레코드의 payload 한 바이트를 뒤집는다
        Path walPath = directory.resolve(SYMBOL + ".wal");
        byte[] bytes = Files.readAllBytes(walPath);
        bytes[bytes.length - 3] ^= 0x7F;
        Files.write(walPath, bytes);

        try (SymbolJournal journal = open()) {
            assertThat(journal.recover().commands()).hasSize(commands.size() - 1);
        }
    }

    @Test
    @DisplayName("스냅샷을 뜨면 WAL 이 비워지고, 복구는 스냅샷에서 시작한다")
    void snapshotCompactsTheWal() throws IOException {
        List<Command> commands = new RandomCommandStream(44L).generate(300);
        MatchingEngine engine = new MatchingEngine(Commands.KRW_BTC);

        Path walPath = directory.resolve(SYMBOL + ".wal");
        try (SymbolJournal journal = open()) {
            commands.forEach(command -> {
                journal.append(command);
                engine.apply(command);
            });
            assertThat(Files.size(walPath)).isGreaterThan(1_000L);

            journal.snapshot(engine.snapshot());
            assertThat(Files.size(walPath))
                    .as("스냅샷이 모든 명령을 담았으므로 WAL 에는 머리만 남는다")
                    .isEqualTo(8L);
        }

        try (SymbolJournal journal = open()) {
            RecoveredState state = journal.recover();
            assertThat(state.findSnapshot()).isPresent();
            assertThat(state.commands()).isEmpty();
            assertThat(state.lastSequence()).isEqualTo(commands.getLast().sequence());
        }
    }

    @Test
    @DisplayName("스냅샷 직후 죽어 WAL 이 남아 있어도 명령이 두 번 적용되지 않는다")
    void skipsCommandsAlreadyCoveredBySnapshot() {
        List<Command> commands = new RandomCommandStream(55L).generate(100);
        MatchingEngine engine = new MatchingEngine(Commands.KRW_BTC);

        try (SymbolJournal journal = open()) {
            commands.forEach(command -> {
                journal.append(command);
                engine.apply(command);
            });
            // 스냅샷 파일만 쓰고 WAL 을 비우기 직전에 죽은 상황을 흉내 낸다
            byte[] payload = SnapshotCodec.encode(engine.snapshot());
            writeSnapshotFileOnly(payload);
        }

        try (SymbolJournal journal = open()) {
            RecoveredState state = journal.recover();
            assertThat(state.findSnapshot()).isPresent();
            assertThat(state.commands())
                    .as("스냅샷이 이미 반영한 명령은 재생 목록에서 빠져야 한다")
                    .isEmpty();
        }
    }

    @Test
    @DisplayName("WAL 머리가 깨졌으면 조용히 비우지 않고 멈춘다")
    void refusesWalWithBadHeader() throws IOException {
        try (SymbolJournal journal = open()) {
            journal.append(new RandomCommandStream(66L).generate(1).getFirst());
        }
        Path walPath = directory.resolve(SYMBOL + ".wal");
        byte[] bytes = Files.readAllBytes(walPath);
        bytes[0] = 'X';
        Files.write(walPath, bytes);

        try (SymbolJournal journal = open()) {
            assertThatThrownBy(journal::recover)
                    .isInstanceOf(WalException.class)
                    .hasMessageContaining("머리");
        }
    }

    @Test
    @DisplayName("스냅샷 + 재생으로 되살린 엔진은 처음부터 재생한 엔진과 같다")
    void snapshotPlusReplayReconstructsIdenticalEngine() {
        List<Command> all = new RandomCommandStream(77L).generate(2_000);
        List<Command> head = all.subList(0, 1_200);
        List<Command> tail = all.subList(1_200, all.size());

        MatchingEngine original = new MatchingEngine(Commands.KRW_BTC);
        try (SymbolJournal journal = open()) {
            head.forEach(command -> {
                journal.append(command);
                original.apply(command);
            });
            journal.snapshot(original.snapshot());
            tail.forEach(command -> {
                journal.append(command);
                original.apply(command);
            });
        }

        // 프로세스가 죽고 새로 뜬 상황
        MatchingEngine recovered;
        List<EngineEvent> replayedEvents = new ArrayList<>();
        try (SymbolJournal journal = open()) {
            RecoveredState state = journal.recover();
            recovered = state.findSnapshot()
                    .map(snapshot -> MatchingEngine.restoredFrom(Commands.KRW_BTC, snapshot))
                    .orElseGet(() -> new MatchingEngine(Commands.KRW_BTC));
            state.commands().forEach(command -> replayedEvents.addAll(recovered.apply(command)));
        }

        assertThat(replayedEvents).as("재생 명령이 없으면 검증이 공허하다").isNotEmpty();
        assertThat(recovered.snapshot()).isEqualTo(original.snapshot());
        assertThat(recovered.depth(Integer.MAX_VALUE)).isEqualTo(original.depth(Integer.MAX_VALUE));
        assertThat(recovered.lastSequence()).isEqualTo(original.lastSequence());
    }

    private void truncate(Path path, long size) throws IOException {
        try (FileChannel channel = FileChannel.open(path, StandardOpenOption.WRITE)) {
            channel.truncate(size);
        }
    }

    private void writeSnapshotFileOnly(byte[] payload) {
        try {
            Path snapshotPath = directory.resolve(SYMBOL + ".snapshot");
            java.nio.ByteBuffer buffer = java.nio.ByteBuffer.allocate(8 + payload.length);
            buffer.putInt(payload.length);
            java.util.zip.CRC32 crc = new java.util.zip.CRC32();
            crc.update(payload);
            buffer.putInt((int) crc.getValue());
            buffer.put(payload);
            Files.write(snapshotPath, buffer.array());
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
