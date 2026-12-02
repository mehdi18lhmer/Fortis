package com.fortis.common.outbox;

/**
 * The TRANSACTIONAL OUTBOX pattern (ARCHITECTURE.md §5 "reliable outbox/worker", §20 default).
 *
 * The problem it solves: after saving a receipt we must also start the Discovery work (an HTTP
 * call to the Python service). If we called Python directly inside the request:
 *   - Python is slow (an LLM call can take seconds) -> the phone waits;
 *   - Python may be down -> do we lose the receipt? do we answer an error although it was saved?
 *
 * The outbox answer: in the SAME database transaction as the receipt, we insert a small "to-do"
 * row in outbox_events. Either BOTH are saved or NEITHER is (that is what a transaction means).
 * A background worker (DiscoveryWorker) later reads the to-do rows, does the slow work, and
 * retries on failure. So: no receipt is ever saved without its to-do, and a crash never loses work.
 *
 * This interface is what PRODUCERS see (only "add"). JdbcOutbox also has the methods the worker uses.
 */
public interface Outbox {

    /**
     * Adds an event to the outbox, in the caller's current transaction.
     * If an event with the same idempotency key already exists, nothing happens.
     */
    void add(OutboxEvent.New event);
}
