package com.fortis.ingestion;

import java.util.Optional;
import java.util.UUID;

/**
 * STEP 4 — Where receipts are stored. This is an INTERFACE: it says WHAT storage can do,
 * not HOW.
 *
 * Why an interface?
 *   Today the receipts live in memory (InMemoryReceiptRepository). On Day 10 they move to
 *   PostgreSQL. Because ReceiptService only knows this interface, we will write a new class
 *   (a JPA version) and the service will not change at all. This is "programming to an
 *   interface".
 */
public interface ReceiptRepository {

    /**
     * Saves the receipt ONLY IF no receipt with the same idempotency key exists yet.
     *
     * This must be ONE atomic operation ("check and save" together, never "check, then save"
     * as two steps). If it were two steps, two requests arriving at the same millisecond could
     * both see "no receipt yet" and both save — a duplicate. Atomic = nobody can sneak in between.
     *
     * @return the receipt that is stored for this key after the call: the given one if it was
     *         saved, or the one that was already there.
     */
    Receipt saveIfAbsent(Receipt receipt);

    /** Finds a receipt by its server id. Optional = "maybe there is one, maybe not" (no null). */
    Optional<Receipt> findById(UUID id);
}
