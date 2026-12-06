package com.fortis.recommendations;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * STEP C — One suggestion as the app reads it (GET /v1/recommendations; ARCHITECTURE.md §12
 * "Recommendations — safe suggestions").
 *
 * @param requiresUserApproval always true: Fortis suggests, the user decides (§19.10)
 * @param writtenBy            TEMPLATE (deterministic) or MODEL (the future Recommendation Agent)
 */
public record RecommendationView(
        UUID id,
        UUID subscriptionId,
        String merchant,
        String action,
        String explanation,
        List<String> reasonCodes,
        List<UUID> evidenceIds,
        List<UUID> researchFindingIds,
        boolean requiresUserApproval,
        String writtenBy,
        Instant createdAt) {
}
