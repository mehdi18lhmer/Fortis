package com.fortis.research;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * POST /v1/research/news on the private AI service: only a provider name and the billing country go out, nothing about
 * any user (ADR 0018).
 */
public record NewsRequest(
        @JsonProperty("schema_version") String schemaVersion,
        @JsonProperty("request_id") String requestId,
        @JsonProperty("provider") String provider,
        @JsonProperty("country") String country) {
}
