package com.fortis.research;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * POST /v1/research/lookup on the private AI service. Only public facts go out: a provider name and a
 * billing country. No user id, no plan the user typed, nothing from their receipts (ADR 0005, ADR 0007).
 */
public record LookupRequest(
        @JsonProperty("schema_version") String schemaVersion,
        @JsonProperty("request_id") String requestId,
        @JsonProperty("provider") String provider,
        @JsonProperty("plan") String plan,
        @JsonProperty("country") String country) {

    public static final String SCHEMA_VERSION = "ai-api-v1";
}
