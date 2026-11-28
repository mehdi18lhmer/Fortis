package com.fortis.ingestion;

/**
 * STEP 5 — Thrown when a client reuses an idempotency key for a DIFFERENT receipt.
 *
 * Same key + same text   = a retry (fine, answer 200 with the first receipt).
 * Same key + other text  = a client bug: the key is supposed to identify ONE receipt.
 * We refuse it instead of guessing which text is right. ApiExceptionHandler (Step 6) turns this
 * exception into "409 Conflict".
 *
 * It extends RuntimeException ("unchecked"), so methods don't need "throws" everywhere.
 */
public class IdempotencyKeyConflictException extends RuntimeException {

    public IdempotencyKeyConflictException() {
        // The message never contains the key or the text: both come from the client and the
        // text may hold personal data.
        super("This idempotency key was already used for a different receipt.");
    }
}
