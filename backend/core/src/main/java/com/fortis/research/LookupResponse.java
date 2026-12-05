package com.fortis.research;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * The AI service's answer. {@code verified} means the AI service read the provider's official page itself
 * and found the same plan, amount and currency there; {@code official} only that the URL is on an
 * official domain (a search snippet there is still unverified).
 *
 * @param status COMPLETED, NO_FINDINGS or PROVIDER_NOT_SUPPORTED
 */
public record LookupResponse(
        @JsonProperty("schema_version") String schemaVersion,
        @JsonProperty("request_id") String requestId,
        @JsonProperty("status") String status,
        @JsonProperty("findings") List<Finding> findings,
        @JsonProperty("domains_version") String domainsVersion,
        @JsonProperty("searches") int searches,
        @JsonProperty("dropped") List<String> dropped,
        @JsonProperty("agent") Agent agent) {

    public static final String COMPLETED = "COMPLETED";
    public static final String NO_FINDINGS = "NO_FINDINGS";
    public static final String PROVIDER_NOT_SUPPORTED = "PROVIDER_NOT_SUPPORTED";

    public record Finding(
            @JsonProperty("plan") String plan,
            @JsonProperty("amount") String amount,
            @JsonProperty("currency") String currency,
            @JsonProperty("billing_cycle") String billingCycle,
            @JsonProperty("tax_treatment") String taxTreatment,
            @JsonProperty("source_url") String sourceUrl,
            @JsonProperty("source_domain") String sourceDomain,
            @JsonProperty("official") boolean official,
            @JsonProperty("verified") boolean verified,
            @JsonProperty("quote") String quote) {
    }

    public record Agent(
            @JsonProperty("model_id") String modelId,
            @JsonProperty("prompt_version") String promptVersion,
            @JsonProperty("agent_version") String agentVersion,
            @JsonProperty("latency_ms") Integer latencyMs) {
    }
}
