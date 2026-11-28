package com.fortis.ingestion;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * STEP 3 — A receipt as Fortis stores it (the "domain object").
 *
 * Why not just store ReceiptRequest?
 *   ReceiptRequest is the shape of the incoming JSON (what the phone sends).
 *   Receipt is what Fortis keeps: it adds the values the SERVER decides — the id and the time.
 *   Keeping them separate means we can change the API without changing what we store, and the
 *   reverse.
 *
 * @param id             a random UUID created by the server; the client never chooses it
 * @param idempotencyKey the client's key, used to detect retries (Step 5)
 * @param text           the receipt text exactly as received
 * @param status         where the receipt is in its life (see ReceiptStatus)
 * @param receivedAt     when the server accepted it, in UTC (ARCHITECTURE.md §6 schema rules)
 */
public record Receipt(UUID id, String idempotencyKey, String text, ReceiptStatus status, Instant receivedAt) {

    /**
     * A "compact constructor": runs every time a Receipt is created. It refuses nulls, so a
     * half-built Receipt can never exist anywhere in the program.
     */
    public Receipt {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(idempotencyKey, "idempotencyKey");
        Objects.requireNonNull(text, "text");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(receivedAt, "receivedAt");
    }

    /** A brand-new receipt: new random id, status RECEIVED, time = now. */
    public static Receipt newReceipt(String idempotencyKey, String text, Instant now) {
        return new Receipt(UUID.randomUUID(), idempotencyKey, text, ReceiptStatus.RECEIVED, now);
    }

    /**
     * Records print all their fields in toString(). The receipt text can contain personal data,
     * so it is left out here: if a Receipt is ever logged by accident, the text does not leak
     * into the logs (ARCHITECTURE.md §13 logging rule).
     */
    @Override
    public String toString() {
        return "Receipt[id=" + id + ", status=" + status + ", receivedAt=" + receivedAt + "]";
    }
}
