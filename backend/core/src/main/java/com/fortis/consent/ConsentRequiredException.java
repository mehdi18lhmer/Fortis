package com.fortis.consent;

/**
 * 403 — the user has not allowed this (source, purpose), so nothing was collected. The response
 * names the consent to ask for and the consent text version to show, so the app can ask the user
 * and then send POST /v1/consents.
 */
public class ConsentRequiredException extends RuntimeException {

    private final String sourceType;
    private final String purpose;
    private final String policyVersion;

    public ConsentRequiredException(String sourceType, String purpose, String policyVersion) {
        super("Consent is required before Fortis can use this data.");
        this.sourceType = sourceType;
        this.purpose = purpose;
        this.policyVersion = policyVersion;
    }

    public String sourceType() {
        return sourceType;
    }

    public String purpose() {
        return purpose;
    }

    public String policyVersion() {
        return policyVersion;
    }
}
