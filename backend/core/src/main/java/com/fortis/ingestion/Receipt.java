package com.fortis.ingestion;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.UUID;

import com.fortis.common.Sha256;

/**
 * STEP 3 — A receipt as Fortis stores it (the "domain object").
 *
 * Why not just store ReceiptRequest?
 *   ReceiptRequest is the shape of the incoming JSON (what the phone sends).
 *   Receipt is what Fortis keeps: it adds the values the SERVER decides — the id, the owner, the
 *   time and the fingerprint. Keeping them separate means we can change the API without changing
 *   what we store, and the reverse.
 *
 * NEW in the PostgreSQL version:
 *   - userId: every receipt belongs to ONE user (from CurrentUser, never from the request).
 *   - contentSha256 instead of text: the raw text is stored separately in evidence_texts so it
 *     can be deleted at its retention date; the fingerprint is enough to detect retries.
 *     Bonus: a Receipt object can never leak the receipt text into a log.
 *
 * In the database a receipt is one row of the "evidence" table (source_type = PASTED_TEXT).
 *
 * @param id             a random UUID created by the server; the client never chooses it
 * @param userId         the owner (users.id)
 * @param idempotencyKey the client's key, used to detect retries; unique PER USER
 * @param contentSha256  SHA-256 hex of the receipt text (see Sha256)
 * @param status         where the receipt is in its life (see ReceiptStatus)
 * @param receivedAt     when the server accepted it, in UTC (ARCHITECTURE.md §6 schema rules)
 */
public record Receipt(
        UUID id,
        UUID userId,
        String idempotencyKey,
        String contentSha256,
        ReceiptStatus status,
        Instant receivedAt) {

    /**
     * A "compact constructor": runs every time a Receipt is created. It refuses nulls, so a
     * half-built Receipt can never exist anywhere in the program.
     */
    public Receipt {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(userId, "userId");
        Objects.requireNonNull(idempotencyKey, "idempotencyKey");
        Objects.requireNonNull(contentSha256, "contentSha256");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(receivedAt, "receivedAt");
    }

    /**
     * A brand-new receipt: new random id, status RECEIVED, time = now.
     *
     * The time is cut to MICROseconds because PostgreSQL stores microseconds. Without this, the
     * first answer could say ...30.123456789Z and a retry (read back from the database) would say
     * ...30.123456Z — the "same" receipt with two different times.
     */
    public static Receipt newReceipt(UUID userId, String idempotencyKey, String text, Instant now) {
        return new Receipt(UUID.randomUUID(), userId, idempotencyKey, Sha256.hex(text),
                ReceiptStatus.RECEIVED, now.truncatedTo(ChronoUnit.MICROS));
    }
}
