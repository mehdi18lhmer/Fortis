package com.fortis.consent;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import tools.jackson.databind.json.JsonMapper;

/**
 * Granting and revoking consent (ARCHITECTURE.md §13 "Consent per source and purpose, logged with
 * policy version, granular scopes and timestamp. Revocation stops new collection").
 *
 * Rules:
 *   - one ACTIVE consent per (user, source, purpose, optional provider scope);
 *   - granting the same terms again changes nothing (a retry or a double tap is harmless);
 *   - granting NEW terms (another scope or policy version) revokes the old consent and stores a new
 *     one, so the history shows exactly what was allowed, and from when to when;
 *   - nothing is ever deleted: revoking sets revoked_at.
 *
 * Every change for a user runs under a lock on that user's row (ConsentRepository.lockUser), so two
 * requests at the same moment cannot both create a consent. The unique index from V10 backs this up.
 */
@Service
public class ConsentService implements ConsentGate {

    /** Bound on the stored scope, so a client cannot store large blobs as "consent details". */
    static final int MAX_SCOPE_CHARS = 2000;

    private final ConsentRepository consents;
    private final JsonMapper json;
    private final Clock clock;
    private final String currentPolicyVersion;

    public ConsentService(ConsentRepository consents, JsonMapper json, Clock clock,
            @Value("${fortis.consent.policy-version}") String currentPolicyVersion) {
        if (currentPolicyVersion == null || currentPolicyVersion.isBlank()) {
            throw new IllegalStateException("Set fortis.consent.policy-version");
        }
        this.consents = consents;
        this.json = json;
        this.clock = clock;
        this.currentPolicyVersion = currentPolicyVersion;
    }

    /** @param created true if a new consent was stored, false if the same one was already active */
    public record Grant(ConsentView consent, boolean created) {
    }

    /** The version of the consent text the app must show before asking the user to agree. */
    @Override
    public String currentPolicyVersion() {
        return currentPolicyVersion;
    }

    /**
     * @throws ConsentPolicyOutdatedException if the user agreed to an older (or unknown) consent text
     * @throws InvalidConsentScopeException   if the scope is too large
     */
    @Transactional
    public Grant grant(UUID userId, ConsentRequest request) {
        if (!currentPolicyVersion.equals(request.policyVersion())) {
            throw new ConsentPolicyOutdatedException(currentPolicyVersion);
        }
        Map<String, Object> scope = request.scope() == null ? Map.of() : request.scope();
        String scopeJson = json.writeValueAsString(scope);
        if (scopeJson.length() > MAX_SCOPE_CHARS) {
            throw new InvalidConsentScopeException("scope must be at most " + MAX_SCOPE_CHARS + " characters of JSON");
        }

        consents.lockUser(userId);
        String provider = providerScope(scope);
        Optional<ConsentView> active = consents.findActive(userId, request.sourceType(), request.purpose(), provider);
        if (active.isPresent()
                && consents.hasSameTerms(userId, active.get().id(), scopeJson, request.policyVersion())) {
            return new Grant(active.get(), false); // already allowed on exactly these terms
        }

        Instant now = clock.instant();
        // New terms replace the old ones: close the old consent first (one active at a time).
        active.ifPresent(old -> consents.revoke(userId, old.id(), now));
        ConsentView stored = consents.insert(userId, request.sourceType(), request.purpose(), scopeJson,
                request.policyVersion(), now);
        return new Grant(stored, true);
    }

    /**
     * Revokes one of the user's consents. Revoking an already-revoked consent changes nothing, so the
     * app can safely retry.
     *
     * @throws ConsentNotFoundException if it is not this user's consent (another user's id: also 404)
     */
    @Transactional
    public void revoke(UUID userId, UUID consentId) {
        consents.lockUser(userId);
        if (consents.revoke(userId, consentId, clock.instant())) {
            return;
        }
        if (!consents.exists(userId, consentId)) {
            throw new ConsentNotFoundException();
        }
        // It exists and was already revoked: nothing to do.
    }

    /**
     * ConsentGate: any ACTIVE consent counts, whatever text version it was given under. A new text
     * version does not silently cancel what the user already allowed; if a change needs everyone
     * to agree again, that is a deliberate migration (revoke + ask), not a side effect.
     */
    @Override
    public boolean isActive(UUID userId, String sourceType, String purpose) {
        return consents.lockActive(userId, sourceType, purpose);
    }

    @Override
    @Transactional
    public boolean isActiveForProvider(UUID userId, String sourceType, String purpose, String provider) {
        return consents.lockActiveForProvider(userId, sourceType, purpose, provider);
    }

    /** The user's consents, active and revoked, newest first. */
    @Transactional(readOnly = true)
    public List<ConsentView> list(UUID userId) {
        return consents.list(userId);
    }

    private static String providerScope(Map<String, Object> scope) {
        Object provider = scope.get("provider");
        return provider instanceof String value ? value : null;
    }
}
