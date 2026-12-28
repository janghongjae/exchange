package com.exchange.wal;

import com.exchange.engine.Command;
import com.exchange.engine.EngineSnapshot;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.CRC32;

/**
 * 심볼 하나의 WAL 과 스냅샷 파일.
 *
 * <h2>기록 순서</h2>
 * 명령은 <b>엔진에 적용하기 전에</b> WAL 에 적힌다. 그래서 이름이 Write-Ahead Log 다.
 * 적힌 뒤 적용 전에 죽으면 재생이 그 명령을 다시 처리하고,
 * 적기 전에 죽으면 그 명령은 애초에 없었던 일이 된다. 두 경우 모두 모순이 남지 않는다.
 *
 * <h2>레코드 형식</h2>
 * <pre>
 *   파일 머리: "EXWAL" + 버전 3바이트
 *   레코드   : [길이 4B][CRC32 4B][payload]
 * </pre>
 * 길이와 CRC 를 함께 두는 이유는 <b>찢어진 꼬리</b> 때문이다.
 * 프로세스가 쓰는 도중 죽으면 마지막 레코드가 중간에 끊긴 채 남는다.
 * 읽을 때 길이가 모자라거나 CRC 가 맞지 않으면 거기서 멈추고 그 뒤를 버린다.
 * 그 레코드는 "적혔다"고 응답한 적이 없는 명령이므로 버려도 약속을 깨지 않는다.
 *
 * <h2>한계</h2>
 * 꼬리가 끊긴 것과 파일 중간이 손상된 것을 완전히 구별하지는 못한다.
 * 버린 바이트 수를 {@link RecoveredState#discardedTailBytes()} 로 올려 보내,
 * 운영에서 경보를 띄울 수 있게 했다.
 *
 * <h2>스레드</h2>
 * 동기화하지 않는다. 심볼당 엔진 스레드 하나만 접근한다는 전제 위에 있다.
 */
public final class SymbolJournal implements AutoCloseable {

    private static final byte[] MAGIC = { 'E', 'X', 'W', 'A', 'L', 0, 0, CommandCodec.VERSION };
    private static final int HEADER_BYTES = 8;
    private static final int FRAME_BYTES = 8;
    private static final int MAX_RECORD_BYTES = 1 << 20;

    private final Path walPath;
    private final Path snapshotPath;
    private final SyncPolicy syncPolicy;
    private final FileChannel wal;

    private SymbolJournal(Path walPath, Path snapshotPath, SyncPolicy syncPolicy, FileChannel wal) {
        this.walPath = walPath;
        this.snapshotPath = snapshotPath;
        this.syncPolicy = syncPolicy;
        this.wal = wal;
    }

    public static SymbolJournal open(Path directory, String symbolId, SyncPolicy syncPolicy) {
        try {
            Files.createDirectories(directory);
            Path walPath = directory.resolve(symbolId + ".wal");
            Path snapshotPath = directory.resolve(symbolId + ".snapshot");

            FileChannel channel = FileChannel.open(walPath,
                    StandardOpenOption.CREATE, StandardOpenOption.READ, StandardOpenOption.WRITE);
            if (channel.size() == 0) {
                channel.write(ByteBuffer.wrap(MAGIC));
                channel.force(true);
            }
            channel.position(channel.size());
            return new SymbolJournal(walPath, snapshotPath, syncPolicy, channel);
        } catch (IOException e) {
            throw new WalException("저널을 열 수 없습니다: " + symbolId, e);
        }
    }

    /**
     * 명령을 기록한다.
     * <p>
     * {@link SyncPolicy#ALWAYS} 면 돌아온 시점에 디스크에 있다.
     * {@link SyncPolicy#GROUP} 이면 파일에 쓰기만 하고, 디스크로 내리는 일은 {@link #sync()} 가 맡는다.
     */
    public void append(Command command) {
        byte[] payload = CommandCodec.encode(command);
        ByteBuffer buffer = ByteBuffer.allocate(FRAME_BYTES + payload.length);
        buffer.putInt(payload.length);
        buffer.putInt(checksum(payload));
        buffer.put(payload);
        buffer.flip();

        try {
            while (buffer.hasRemaining()) {
                wal.write(buffer);
            }
            if (syncPolicy == SyncPolicy.ALWAYS) {
                wal.force(false);
            }
        } catch (IOException e) {
            throw new WalException("WAL 기록에 실패했습니다: " + walPath, e);
        }
    }

    /**
     * 지금까지 기록된 내용을 디스크로 내린다. 그룹 커밋에서 동기화 스레드가 부른다.
     * <p>
     * {@code append} 와 다른 스레드에서 동시에 불릴 수 있다. {@link java.nio.channels.FileChannel}
     * 은 여러 스레드가 함께 써도 안전하고, 쓰는 도중에 내려가 마지막 레코드가 잘리더라도
     * 복구가 CRC 로 걸러 낸다. 잘린 레코드는 아직 "적혔다"고 응답한 적이 없는 명령이다.
     */
    public void sync() {
        try {
            wal.force(false);
        } catch (IOException e) {
            throw new WalException("WAL 동기화에 실패했습니다: " + walPath, e);
        }
    }

    /**
     * 스냅샷을 저장하고 WAL 을 비운다.
     * <p>
     * 순서가 중요하다. 스냅샷을 먼저 <b>원자적으로</b> 갈아 끼운 뒤에야 WAL 을 비운다.
     * 그 사이에 죽으면 스냅샷과 (이미 반영된) WAL 이 함께 남지만,
     * 재생이 스냅샷 시퀀스 이하의 명령을 건너뛰므로 두 번 적용되지 않는다.
     * 반대 순서였다면 WAL 을 비운 직후 죽을 때 상태를 통째로 잃는다.
     */
    public void snapshot(EngineSnapshot snapshot) {
        byte[] payload = SnapshotCodec.encode(snapshot);
        Path temporary = snapshotPath.resolveSibling(snapshotPath.getFileName() + ".tmp");

        try {
            try (FileChannel channel = FileChannel.open(temporary, StandardOpenOption.CREATE,
                    StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
                ByteBuffer buffer = ByteBuffer.allocate(FRAME_BYTES + payload.length);
                buffer.putInt(payload.length);
                buffer.putInt(checksum(payload));
                buffer.put(payload);
                buffer.flip();
                while (buffer.hasRemaining()) {
                    channel.write(buffer);
                }
                channel.force(true);
            }
            Files.move(temporary, snapshotPath,
                    StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);

            wal.truncate(HEADER_BYTES);
            wal.position(HEADER_BYTES);
            wal.force(true);
        } catch (IOException e) {
            throw new WalException("스냅샷 저장에 실패했습니다: " + snapshotPath, e);
        }
    }

    /** 디스크에 남아 있는 상태를 읽는다. 엔진을 세우기 전에 한 번 호출한다. */
    public RecoveredState recover() {
        EngineSnapshot snapshot = readSnapshot();
        long skipUpTo = snapshot == null ? 0L : snapshot.lastSequence();

        List<Command> commands = new ArrayList<>();
        long discarded;

        try (InputStream raw = Files.newInputStream(walPath);
             DataInputStream in = new DataInputStream(new BufferedInputStream(raw))) {

            byte[] magic = in.readNBytes(HEADER_BYTES);
            if (magic.length < HEADER_BYTES || !java.util.Arrays.equals(magic, MAGIC)) {
                throw new WalException("WAL 머리가 올바르지 않습니다: " + walPath);
            }
            long consumed = HEADER_BYTES;
            long total = Files.size(walPath);

            while (true) {
                RawRecord record = readRecord(in);
                if (record == null) {
                    break;
                }
                consumed += FRAME_BYTES + record.payload().length;
                Command command = CommandCodec.decode(record.payload());
                // 스냅샷이 이미 반영한 명령은 건너뛴다. 두 번 적용하면 상태가 달라진다.
                if (command.sequence() > skipUpTo) {
                    commands.add(command);
                }
            }
            discarded = total - consumed;
        } catch (IOException e) {
            throw new WalException("WAL 을 읽을 수 없습니다: " + walPath, e);
        }

        return new RecoveredState(snapshot, commands, discarded);
    }

    private record RawRecord(byte[] payload) {
    }

    /** @return 더 읽을 온전한 레코드가 없으면 null */
    private RawRecord readRecord(DataInputStream in) throws IOException {
        int length;
        try {
            length = in.readInt();
        } catch (EOFException e) {
            return null;
        }
        if (length <= 0 || length > MAX_RECORD_BYTES) {
            return null;
        }
        int expectedChecksum;
        try {
            expectedChecksum = in.readInt();
        } catch (EOFException e) {
            return null;
        }
        byte[] payload = in.readNBytes(length);
        if (payload.length < length || checksum(payload) != expectedChecksum) {
            return null;
        }
        return new RawRecord(payload);
    }

    private EngineSnapshot readSnapshot() {
        if (!Files.exists(snapshotPath)) {
            return null;
        }
        try (DataInputStream in = new DataInputStream(
                new BufferedInputStream(Files.newInputStream(snapshotPath)))) {
            int length = in.readInt();
            int expectedChecksum = in.readInt();
            if (length <= 0) {
                throw new WalException("스냅샷 길이가 올바르지 않습니다: " + snapshotPath);
            }
            byte[] payload = in.readNBytes(length);
            if (payload.length < length || checksum(payload) != expectedChecksum) {
                // 원자적 교체를 쓰므로 여기에 올 일이 없어야 한다. 왔다면 디스크가 상한 것이다.
                throw new WalException("스냅샷이 손상되었습니다: " + snapshotPath);
            }
            return SnapshotCodec.decode(payload);
        } catch (EOFException e) {
            throw new WalException("스냅샷이 잘려 있습니다: " + snapshotPath, e);
        } catch (IOException e) {
            throw new WalException("스냅샷을 읽을 수 없습니다: " + snapshotPath, e);
        }
    }

    private static int checksum(byte[] payload) {
        CRC32 crc = new CRC32();
        crc.update(payload);
        return (int) crc.getValue();
    }

    /** 두 번 닫아도 안전하다. 기동 실패 정리 경로에서 중복 호출될 수 있다. */
    @Override
    public void close() {
        if (!wal.isOpen()) {
            return;
        }
        try {
            wal.force(true);
            wal.close();
        } catch (IOException e) {
            throw new WalException("저널을 닫을 수 없습니다: " + walPath, e);
        }
    }
}
