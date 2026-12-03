package com.fortis.consent;

/** 400 — the consent scope breaks a rule that @Valid cannot check (its total size). */
public class InvalidConsentScopeException extends RuntimeException {

    public InvalidConsentScopeException(String message) {
        super(message);
    }
}
