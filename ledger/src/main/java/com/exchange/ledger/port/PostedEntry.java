package com.exchange.ledger.port;

import com.exchange.ledger.domain.EntryRef;
import com.exchange.ledger.domain.EventType;
import com.exchange.ledger.domain.JournalLine;

import java.time.Instant;
import java.util.List;

/**
 * 원장에 기록된 분개.
 *
 * @param alreadyExisted 같은 {@link EntryRef} 가 이미 있어 이번 호출이 아무것도 바꾸지 않았으면 true.
 *                       멱등 재시도였음을 호출자가 구분할 수 있게 한다.
 */
public record PostedEntry(
        long id,
        EntryRef ref,
        EventType eventType,
        Instant occurredAt,
        Instant recordedAt,
        List<JournalLine> lines,
        boolean alreadyExisted) {

    public PostedEntry {
        lines = List.copyOf(lines);
    }

    public PostedEntry asReplay() {
        return new PostedEntry(id, ref, eventType, occurredAt, recordedAt, lines, true);
    }
}
