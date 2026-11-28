package com.fortis.ingestion;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.stereotype.Repository;

/**
 * STEP 4 — A temporary ReceiptRepository that keeps receipts in memory.
 *
 * TEMPORARY: everything is lost when the app stops. It is replaced by a PostgreSQL (JPA)
 * version on Day 10. It is good enough to build and test the whole flow today.
 *
 * @Repository marks this as a storage bean. Spring creates ONE instance and gives it to anyone
 * who asks for a ReceiptRepository (here: ReceiptService).
 *
 * Why ConcurrentHashMap and not HashMap?
 *   A web server handles many requests at the same time, on different threads. A normal HashMap
 *   can break (lose entries, or worse) when two threads write at once. ConcurrentHashMap is
 *   built for that, and its putIfAbsent() is atomic — exactly what saveIfAbsent() promises.
 */
@Repository
public class InMemoryReceiptRepository implements ReceiptRepository {

    /** Receipts by idempotency key: this is what makes "one receipt per key" cheap to check. */
    private final Map<String, Receipt> byKey = new ConcurrentHashMap<>();

    /** Receipts by id, for findById(). */
    private final Map<UUID, Receipt> byId = new ConcurrentHashMap<>();

    @Override
    public Receipt saveIfAbsent(Receipt receipt) {
        // putIfAbsent returns null if the key was free (our receipt is now stored),
        // or the receipt that was already stored for this key (ours is NOT stored).
        Receipt existing = byKey.putIfAbsent(receipt.idempotencyKey(), receipt);
        if (existing != null) {
            return existing;
        }
        byId.put(receipt.id(), receipt);
        return receipt;
    }

    @Override
    public Optional<Receipt> findById(UUID id) {
        return Optional.ofNullable(byId.get(id));
    }
}
