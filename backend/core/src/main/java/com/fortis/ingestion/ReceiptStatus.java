package com.fortis.ingestion;

/**
 * STEP 3 — Where a receipt is in its life. Same names as the CHECK constraint on evidence.status
 * (database/migrations/V1__core_tables.sql), so a value read from the database always fits here.
 *
 * An enum is a fixed list of allowed values. Using an enum instead of a String means a typo
 * like "RECIEVED" cannot compile, and the JSON always shows one of these exact names.
 *
 *   RECEIVED      saved, waiting for the Discovery worker
 *   EXTRACTED     the Discovery Agent proposed a subscription (a discovery candidate exists)
 *   NEEDS_REVIEW  something was read but key fields are missing; the user must check it
 *   INVALID       not a subscription receipt (the agent abstained), or it could not be processed
 *   REDACTED      the raw text was removed (retention or user request); the row stays for audit
 */
public enum ReceiptStatus {
    RECEIVED,
    EXTRACTED,
    NEEDS_REVIEW,
    INVALID,
    REDACTED
}
