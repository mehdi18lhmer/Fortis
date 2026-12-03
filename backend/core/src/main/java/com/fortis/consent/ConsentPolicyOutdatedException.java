package com.fortis.consent;

/**
 * 409 — the user agreed to a consent text that is not the current one. The app must show the
 * current text (its version is in the response) and ask again. A consent is only valid for the
 * text the user actually saw.
 */
public class ConsentPolicyOutdatedException extends RuntimeException {

    private final String currentPolicyVersion;

    public ConsentPolicyOutdatedException(String currentPolicyVersion) {
        super("The consent text has changed. Show the current version and ask again.");
        this.currentPolicyVersion = currentPolicyVersion;
    }

    public String currentPolicyVersion() {
        return currentPolicyVersion;
    }
}
