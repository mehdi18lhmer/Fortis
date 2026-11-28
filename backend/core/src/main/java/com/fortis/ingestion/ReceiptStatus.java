package com.fortis.ingestion;

/**
 * STEP 3 — Where a receipt is in its life.
 *
 * An enum is a fixed list of allowed values. Using an enum instead of a String means a typo
 * like "RECIEVED" cannot compile, and the JSON always shows one of these exact names.
 *
 * For now a receipt is only RECEIVED. Later steps add the next states, for example
 * EXTRACTED (the Discovery Agent read it) or INVALID (it could not be read).
 */
public enum ReceiptStatus {
    RECEIVED
}
