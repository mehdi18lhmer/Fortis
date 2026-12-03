package com.fortis.discovery;

import java.util.Map;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * STEP 3 — What Python answers from POST /v1/discovery/extract.
 *
 * Example:
 * <pre>
 * {
 *   "schema_version": "ai-api-v1", "request_id": "…", "status": "COMPLETED",
 *   "fields": {
 *     "merchant":     {"value": "Canva", "quote": "Canva Pro"},
 *     "amount":       {"value": "110.00", "quote": "Total: 110.00 MAD"},
 *     "renewal_date": null,  …
 *   },
 *   "abstention_reason": null,
 *   "agent": {"model_id": "openai/gpt-oss-120b", "prompt_version": "discovery-prompt-v1",
 *             "agent_version": "discovery-agent-0.1.0", "latency_ms": 1840}
 * }
 * </pre>
 *
 * IMPORTANT: this is an LLM's PROPOSAL, not a fact (ARCHITECTURE.md §19 invariants 4, 5, 10).
 * Java checks it again with ExtractionValidator before anything is stored.
 *
 * @param status           COMPLETED (fields were read) or ABSTAINED (not a subscription receipt)
 * @param fields           field name (see DiscoveryFields) -> value + quote, or null when unknown
 * @param abstentionReason short code when ABSTAINED, e.g. NOT_A_SUBSCRIPTION_RECEIPT
 */
public record ExtractionResponse(
        @JsonProperty("schema_version") String schemaVersion,
        @JsonProperty("request_id") String requestId,
        @JsonProperty("status") String status,
        @JsonProperty("fields") Map<String, ExtractedField> fields,
        @JsonProperty("abstention_reason") String abstentionReason,
        @JsonProperty("agent") AgentInfo agent) {

    public static final String COMPLETED = "COMPLETED";
    public static final String ABSTAINED = "ABSTAINED";

    /**
     * One extracted field.
     *
     * @param value the value, as a string ("110.00", "MAD", "MONTHLY", "2026-12-21", …)
     * @param quote the EXACT words from the receipt that support the value (the "source span").
     *              No quote = no evidence = the field is treated as unknown.
     */
    public record ExtractedField(
            @JsonProperty("value") String value,
            @JsonProperty("quote") String quote) {
    }

    /** Which model and prompt produced this, for the agent_runs audit row (§6.2). */
    public record AgentInfo(
            @JsonProperty("model_id") String modelId,
            @JsonProperty("prompt_version") String promptVersion,
            @JsonProperty("agent_version") String agentVersion,
            @JsonProperty("latency_ms") Integer latencyMs) {
    }
}
