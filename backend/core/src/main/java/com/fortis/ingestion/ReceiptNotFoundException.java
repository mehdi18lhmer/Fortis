package com.fortis.ingestion;

/** 404 — no such receipt FOR THIS USER (another user's id also gives 404). */
public class ReceiptNotFoundException extends RuntimeException {

    public ReceiptNotFoundException() {
        super("No such receipt.");
    }
}
