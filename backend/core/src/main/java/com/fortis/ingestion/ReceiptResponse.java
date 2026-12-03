package com.fortis.ingestion;

import java.time.Instant;
import java.util.UUID;

/**
 * STEP 3 — The JSON the API sends back after receiving a receipt.
 *
 * Example:
 *   {"receiptId": "6f1c…", "status": "RECEIVED", "receivedAt": "2026-11-28T10:15:30.123Z"}
 *
 * Notice what is NOT here: the receipt text. The client already has it, and not echoing personal
 * data back is safer. Only what the client needs is returned.
 */
public record ReceiptResponse(UUID receiptId, ReceiptStatus status, Instant receivedAt) {

    /** Builds the response from a stored Receipt (a small "mapper" method). */
    public static ReceiptResponse from(Receipt receipt) {
        return new ReceiptResponse(receipt.id(), receipt.status(), receipt.receivedAt());
    }
}
