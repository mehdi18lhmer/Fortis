package com.fortis.research;

import java.time.Instant;
import java.util.List;

/**
 * GET/POST /v1/subscriptions/{id}/price-check: what Fortis knows about the official price of this
 * subscription's provider (ARCHITECTURE.md §3.2, ADR 0007).
 *
 * @param status             NOT_CHECKED, CHECKING, DONE, NOT_SUPPORTED (no known official site for this
 *                           provider), FAILED (the last check could not finish), EXPIRED (last check too old)
 * @param officialPrices     VERIFIED prices only: read by Fortis on the provider's own site, not expired
 * @param unverifiedFindings prices seen only in search snippets or on other sites: counted, never shown as fact
 * @param comparison         the user's price against the matching official plan, or null when nothing to compare
 * @param domainsVersion     the official-domain list used; "-draft" until the team approves it (§20)
 * @param latestChange       the last official price change of the user's plan that Fortis told them about (price
 *                           watch, ADR 0016), within the last 90 days; null when there was none
 * @param countryVat         the billing country's VAT rate as read on its tax authority's own site (ADR 0017); null
 *                           when Fortis has no verified, current, unambiguous rate. Context only: it never explains
 *                           a difference between the user's price and the official one (§14).
 */
public record PriceCheckView(String status, String provider, String country, Instant checkedAt, Instant expiresAt,
        List<OfficialPrice> officialPrices, int unverifiedFindings, Comparison comparison, String domainsVersion,
        OfficialChange latestChange, CountryVat countryVat) {

    /**
     * @param rateKind DIGITAL_SERVICES (the rate for electronic services, when the tax authority's page says so) or
     *                 STANDARD
     */
    public record CountryVat(String country, String ratePercent, String rateKind, String appliesTo, String sourceUrl,
            String sourceDomain, Instant checkedAt, String domainsVersion) {
    }

    /** An official price change between two checks: both amounts, the source page and both check dates. */
    public record OfficialChange(String plan, String currency, String billingCycle, String oldAmount, String newAmount,
            String sourceUrl, Instant previousCheckedAt, Instant checkedAt) {
    }

    public record OfficialPrice(String plan, String amount, String currency, String billingCycle, String taxTreatment,
            String sourceUrl, String sourceDomain, Instant retrievedAt, boolean matchesYourPlan) {
    }

    /**
     * @param result     SAME, YOU_PAY_MORE, YOU_PAY_LESS, NOT_COMPARABLE (other currency or billing cycle),
     *                   NO_MATCHING_PLAN, YOUR_PRICE_UNKNOWN. A difference is never called a tax (§14).
     * @param difference your amount minus the official one, same currency and cycle; null otherwise
     */
    public record Comparison(String result, String yourPlan, String yourAmount, String yourCurrency, String yourBillingCycle,
            String officialPlan, String officialAmount, String difference) {
    }
}
