package com.exchange.trading.application;

import com.exchange.wal.SyncPolicy;

import java.nio.file.Path;

/**
 * WAL 설정.
 *
 * @param directory             저널 파일이 놓일 디렉터리
 * @param syncPolicy            fsync 시점. 운영은 {@link SyncPolicy#ALWAYS}.
 * @param snapshotEveryCommands 몇 개의 명령마다 스냅샷을 뜰지.
 *                              작게 잡으면 복구가 빨라지는 대신 스냅샷 중 엔진이 잠깐 멈추는 일이 잦아진다.
 */
public record JournalConfig(Path directory, SyncPolicy syncPolicy, int snapshotEveryCommands) {

    public JournalConfig {
        if (snapshotEveryCommands <= 0) {
            throw new IllegalArgumentException("스냅샷 주기는 1 이상이어야 합니다");
        }
    }

    public static JournalConfig of(Path directory) {
        return new JournalConfig(directory, SyncPolicy.ALWAYS, 1_000);
    }
}
