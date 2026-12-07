package com.fortis.explore;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * One curated service (service_catalog + merchants) as the Explore screen shows it (§15 screen 6):
 * the pricing region, the verification date and the source are always visible.
 *
 * @param description      in the requested language; English or another language if that one is missing; null if none
 * @param availability     AVAILABLE, LIMITED or UNKNOWN (UNAVAILABLE entries are never listed)
 * @param catalogVerifiedAt when the team last checked this entry
 * @param stale            true if that check is older than fortis.catalog.stale-after: the app says "may be out of date"
 * @param catalogSource    where the entry came from (e.g. "manual-review")
 * @param matchesInterests the category is one of the interests the user declared
 * @param prices           current verified official prices in the requested country; empty without a country
 */
public record ExploreServiceView(
        UUID id,
        String name,
        String category,
        List<String> regions,
        String description,
        String availability,
        Instant catalogVerifiedAt,
        boolean stale,
        String catalogSource,
        boolean matchesInterests,
        List<PlanPrice> prices) {

    /**
     * A plan price the Research Agent found on the provider's official site and that was verified
     * and has not expired (§19: stale findings are never shown as current).
     *
     * @param amount a decimal string ("39.99"), never a float
     */
    public record PlanPrice(
            String plan,
            String amount,
            String currency,
            String billingCycle,
            String taxTreatment,
            String sourceUrl,
            Instant retrievedAt,
            Instant verifiedAt,
            Instant expiresAt) {
    }
}
