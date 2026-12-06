package com.fortis.support;

import java.util.UUID;

import com.fortis.consent.ConsentGate;

/**
 * A ConsentGate for tests WITHOUT a database (unit tests, @WebMvcTest): every consent is active.
 * The real consent rules are tested against PostgreSQL in ConsentIntegrationTest and
 * ReceiptConsentIntegrationTest.
 */
public class AllowAllConsents implements ConsentGate {

    @Override
    public boolean isActive(UUID userId, String sourceType, String purpose) {
        return true;
    }

    @Override
    public boolean isActiveForProvider(UUID userId, String sourceType, String purpose, String provider) {
        return true;
    }

    @Override
    public String currentPolicyVersion() {
        return "consent-v1-draft";
    }
}
