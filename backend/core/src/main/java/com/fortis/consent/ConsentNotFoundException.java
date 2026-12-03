package com.fortis.consent;

/** 404 — no such consent FOR THIS USER (another user's id also gives 404). */
public class ConsentNotFoundException extends RuntimeException {

    public ConsentNotFoundException() {
        super("No such consent.");
    }
}
