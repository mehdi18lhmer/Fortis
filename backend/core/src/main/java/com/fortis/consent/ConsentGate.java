package com.fortis.consent;

import java.util.UUID;

/**
 * What OTHER modules use to ask "may Fortis collect / process this user's data for this purpose?"
 * (ARCHITECTURE.md §19.1 "User/source consent is verified before ingestion"; §8.1 "revoked consent
 * => stop intake"). Implemented by ConsentService.
 *
 * An interface, so ingestion and discovery depend on the RULE, not on the database, and their unit
 * tests can use a simple fake.
 */
public interface ConsentGate {

    /**
     * True if the user has an active consent for this source and purpose. Inside a transaction the
     * consent row is locked FOR SHARE until the transaction ends, so a revoke that arrives at the
     * same moment waits: the data is either collected before the revoke, or not at all.
     */
    boolean isActive(UUID userId, String sourceType, String purpose);

    /** True if the user has an active consent for this source, purpose and provider scope. */
    boolean isActiveForProvider(UUID userId, String sourceType, String purpose, String provider);

    /** The consent text version the app must show when asking (see ConsentService). */
    String currentPolicyVersion();

    /**
     * @throws ConsentRequiredException (HTTP 403) if the user has no active consent for this source
     *         and purpose. The exception says exactly which consent to ask for.
     */
    default void requireActive(UUID userId, String sourceType, String purpose) {
        if (!isActive(userId, sourceType, purpose)) {
            throw new ConsentRequiredException(sourceType, purpose, currentPolicyVersion());
        }
    }

    default void requireActiveForProvider(UUID userId, String sourceType, String purpose, String provider) {
        if (!isActiveForProvider(userId, sourceType, purpose, provider)) {
            throw new ConsentRequiredException(sourceType, purpose, currentPolicyVersion());
        }
    }
}
