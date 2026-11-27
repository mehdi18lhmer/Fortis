package com.fortis.ingestion;

/**
 * The JSON body of POST /v1/evidence/receipts (ARCHITECTURE.md §11.1).
 *
 * idempotencyKey: a unique key chosen by the client, so a retried request is not saved twice.
 * text:           the receipt text the user pasted or forwarded.
 */
public record ReceiptRequest(String idempotencyKey, String text) {
}
