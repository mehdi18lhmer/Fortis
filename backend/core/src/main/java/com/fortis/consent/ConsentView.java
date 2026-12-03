package com.fortis.consent;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * One consent as the app sees it (and as it is stored: one row of the consents table, V1 + V10).
 *
 * A revoked consent is never deleted: it stays as the record of what the user agreed to and when
 * (§13 "logged with policy version, granular scopes and timestamp").
 *
 * @param revokedAt null while the consent is active
 * @param active    true until it is revoked
 */
public record ConsentView(
        UUID id,
        String sourceType,
        String purpose,
        Map<String, Object> scope,
        String policyVersion,
        Instant grantedAt,
        Instant revokedAt,
        boolean active) {
}
