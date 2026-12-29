package com.exchange.trading.application;

import com.exchange.engine.Command;
import com.exchange.engine.EngineEvent;

import java.util.List;

/** 원장에 반영할 명령 하나와 그로 인해 발생한 이벤트들. */
public record ProjectedCommand(Command command, List<EngineEvent> events) {

    public ProjectedCommand {
        events = List.copyOf(events);
    }

    public long sequence() {
        return command.sequence();
    }
}
