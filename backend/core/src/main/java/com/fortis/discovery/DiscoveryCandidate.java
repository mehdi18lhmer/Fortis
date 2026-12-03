package com.fortis.discovery;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * One row of discovery_candidates: what the Discovery Agent PROPOSED for one receipt.
 *
 * It is kept separate from subscriptions on purpose (ARCHITECTURE.md §3.1): the LLM can be
 * wrong, so nothing becomes a subscription until the user confirms or corrects it (step 4).
 *
 * @param fields        known fields only (see DiscoveryFields), already checked by ExtractionValidator
 * @param quotes        the receipt words supporting each known field
 * @param unknownFields fields the agent could not find or that were rejected
 * @param quality       COMPLETE / PARTIAL / AMBIGUOUS
 * @param reviewStatus  PENDING_USER_REVIEW, CONFIRMED, CORRECTED, REJECTED or EXPIRED
 * @param subscriptionId set once the user confirmed it into a subscription
 */
public record DiscoveryCandidate(
        UUID id,
        UUID userId,
        UUID evidenceId,
        Map<String, String> fields,
        Map<String, String> quotes,
        List<String> unknownFields,
        String quality,
        String reviewStatus,
        UUID subscriptionId,
        Instant createdAt) {

    public static final String PENDING = "PENDING_USER_REVIEW";
    public static final String CONFIRMED = "CONFIRMED";
    public static final String CORRECTED = "CORRECTED";
    public static final String REJECTED = "REJECTED";

    public boolean isPending() {
        return PENDING.equals(reviewStatus);
    }
}
