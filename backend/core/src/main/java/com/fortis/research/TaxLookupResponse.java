package com.fortis.research;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * The AI service's VAT answer. {@code verified}: the AI service read the tax authority's own page itself and found the
 * same rate next to VAT wording there; {@code official}: only that the URL is on the country's tax authority list.
 *
 * @param status COMPLETED, NO_FINDINGS or COUNTRY_NOT_SUPPORTED
 */
public record TaxLookupResponse(
        @JsonProperty("schema_version") String schemaVersion,
        @JsonProperty("request_id") String requestId,
        @JsonProperty("status") String status,
        @JsonProperty("findings") List<Rate> findings,
        @JsonProperty("domains_version") String domainsVersion,
        @JsonProperty("searches") int searches,
        @JsonProperty("dropped") List<String> dropped,
        @JsonProperty("agent") LookupResponse.Agent agent) {

    public static final String COUNTRY_NOT_SUPPORTED = "COUNTRY_NOT_SUPPORTED";

    /** @param rateKind STANDARD, REDUCED, DIGITAL_SERVICES or OTHER (the kind only when the quote says it) */
    public record Rate(
            @JsonProperty("rate_percent") String ratePercent,
            @JsonProperty("rate_kind") String rateKind,
            @JsonProperty("applies_to") String appliesTo,
            @JsonProperty("source_url") String sourceUrl,
            @JsonProperty("source_domain") String sourceDomain,
            @JsonProperty("official") boolean official,
            @JsonProperty("verified") boolean verified,
            @JsonProperty("quote") String quote) {
    }
}
