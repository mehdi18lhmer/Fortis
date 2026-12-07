package com.fortis.ingestion;

import java.util.Optional;
import java.util.UUID;

/**
 * STEP 4 — Where receipts are stored. This is an INTERFACE: it says WHAT storage can do,
 * not HOW.
 *
 * Why an interface?
 *   First the receipts lived in memory (InMemoryReceiptRepository). Now they live in PostgreSQL
 *   (JdbcReceiptRepository). ReceiptService only knows this interface, so it did not need to
 *   learn anything about SQL. This is "programming to an interface".
 *
 * NEW: every method takes the owner's user id. Storage can never be asked "give me receipt X"
 * without "...for user U" — that is how one user can never read another user's receipt.
 */
public interface ReceiptRepository {

    /**
     * Saves the receipt and its text ONLY IF this user has no receipt with the same idempotency
     * key yet.
     *
     * This must be ONE atomic operation ("check and save" together, never "check, then save"
     * as two steps). If it were two steps, two requests arriving at the same millisecond could
     * both see "no receipt yet" and both save — a duplicate. Atomic = nobody can sneak in between.
     *
     * @param receipt the new receipt
     * @param text    the raw receipt text (stored separately, deletable at its retention date)
     * @return the receipt that is stored for (user, key) after the call: the given one if it was
     *         saved, or the one that was already there.
     */
    Receipt saveIfAbsent(Receipt receipt, String text);

    /**
     * Saves evidence arriving from a named channel. Implementations that do not persist provenance
     * may keep the existing in-memory behavior; the production repository stores both values.
     */
    default Receipt saveIfAbsent(Receipt receipt, String text, String sourceType, String channel) {
        return saveIfAbsent(receipt, text);
    }

    /** Finds one of THIS user's receipts by id. Another user's receipt id gives Optional.empty(). */
    Optional<Receipt> findById(UUID userId, UUID id);
}
