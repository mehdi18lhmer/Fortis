package com.fortis.common.outbox;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/** A fake Outbox for unit tests: it only remembers what was added. */
public class InMemoryOutbox implements Outbox {

    private final List<OutboxEvent.New> events = new CopyOnWriteArrayList<>();

    @Override
    public void add(OutboxEvent.New event) {
        if (events.stream().noneMatch(e -> e.idempotencyKey().equals(event.idempotencyKey()))) {
            events.add(event);
        }
    }

    public List<OutboxEvent.New> events() {
        return List.copyOf(events);
    }
}
