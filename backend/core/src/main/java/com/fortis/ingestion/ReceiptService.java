package com.fortis.ingestion;

import java.time.Clock;

import org.springframework.stereotype.Service;

/**
 * STEP 3 + STEP 5 — The business rules for receiving a receipt.
 *
 * The 3 layers and their jobs:
 *   Controller  = HTTP only: read the request, call the service, choose the status code.
 *   Service     = the RULES (this class): what is a new receipt, what is a retry, what is a conflict.
 *   Repository  = storage only: save and find.
 * Because the rules live here and nowhere else, the same rules apply if receipts later also
 * arrive by email forwarding or a Gmail sync, not only through this HTTP endpoint.
 *
 * @Service marks this as a business-logic bean; Spring creates one instance.
 */
@Service
public class ReceiptService {

    private final ReceiptRepository repository;
    private final Clock clock;

    /**
     * CONSTRUCTOR INJECTION: Spring sees this constructor and passes in the beans it needs
     * (the repository from Step 4 and the Clock from ClockConfig). We never write "new" for them.
     * The fields are final, so they can never change after the service is built.
     */
    public ReceiptService(ReceiptRepository repository, Clock clock) {
        this.repository = repository;
        this.clock = clock;
    }

    /**
     * The result of receiving a receipt.
     *
     * @param receipt the stored receipt (new, or the one saved earlier with the same key)
     * @param created true = this call created it (HTTP 201); false = it was a retry (HTTP 200)
     */
    public record IntakeResult(Receipt receipt, boolean created) {
    }

    /**
     * STEP 5 — IDEMPOTENCY: receiving the same receipt twice must not create two receipts.
     *
     * Phones lose network and retry. Without this, one receipt could become two subscriptions
     * and two reminders (ARCHITECTURE.md §19: duplicate event => single record).
     *
     *   1st time with a key          -> save it, created = true   -> 201 Created
     *   same key + same text again   -> return the FIRST receipt  -> 200 OK (same receiptId)
     *   same key + different text    -> IdempotencyKeyConflictException -> 409 Conflict
     *
     * TODO (Day 20, login): the key must be unique PER USER, not for the whole app; otherwise
     * two users who pick the same key would collide.
     */
    public IntakeResult receive(ReceiptRequest request) {
        Receipt candidate = Receipt.newReceipt(request.idempotencyKey(), request.text(), clock.instant());

        // One atomic call: either our candidate is saved, or we get the receipt that already
        // had this key. Two parallel requests can never both be "created" (see ReceiptRepository).
        Receipt stored = repository.saveIfAbsent(candidate);

        if (stored == candidate) {
            return new IntakeResult(stored, true); // ours was saved: a new receipt
        }
        if (stored.text().equals(request.text())) {
            return new IntakeResult(stored, false); // a retry of the same receipt
        }
        throw new IdempotencyKeyConflictException(); // same key, different receipt
    }
}
