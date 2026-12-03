package com.fortis.ingestion;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * STEP 4 — A ReceiptRepository that keeps receipts in memory.
 *
 * It is NO LONGER the app's storage: JdbcReceiptRepository (PostgreSQL) replaced it. That is why
 * the @Repository annotation was removed — without it Spring does not create this bean, so there
 * is exactly one ReceiptRepository in the app. It stays because fast unit tests
 * (ReceiptServiceTest, ReceiptControllerTest) use it: they test the RULES without a database.
 *
 * Why ConcurrentHashMap and not HashMap?
 *   A web server handles many requests at the same time, on different threads. A normal HashMap
 *   can break (lose entries, or worse) when two threads write at once. ConcurrentHashMap is
 *   built for that, and its putIfAbsent() is atomic — exactly what saveIfAbsent() promises.
 */
public class InMemoryReceiptRepository implements ReceiptRepository {

    /** The key of the "one receipt per (user, idempotency key)" rule. */
    private record OwnerKey(UUID userId, String idempotencyKey) {
    }

    private final Map<OwnerKey, Receipt> byKey = new ConcurrentHashMap<>();
    private final Map<UUID, Receipt> byId = new ConcurrentHashMap<>();
    private final Map<UUID, String> texts = new ConcurrentHashMap<>();

    @Override
    public Receipt saveIfAbsent(Receipt receipt, String text) {
        // putIfAbsent returns null if the key was free (our receipt is now stored),
        // or the receipt that was already stored for this key (ours is NOT stored).
        Receipt existing = byKey.putIfAbsent(new OwnerKey(receipt.userId(), receipt.idempotencyKey()), receipt);
        if (existing != null) {
            return existing;
        }
        byId.put(receipt.id(), receipt);
        texts.put(receipt.id(), text);
        return receipt;
    }

    @Override
    public Optional<Receipt> findById(UUID userId, UUID id) {
        return Optional.ofNullable(byId.get(id)).filter(receipt -> receipt.userId().equals(userId));
    }

    /** For tests: the stored text of a receipt. */
    public Optional<String> textOf(UUID id) {
        return Optional.ofNullable(texts.get(id));
    }
}
