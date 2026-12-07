package com.fortis.research;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * POST /v1/research/tax-lookup on the private AI service: only a billing country goes out, nothing about any user
 * (ADR 0017).
 */
public record TaxLookupRequest(
        @JsonProperty("schema_version") String schemaVersion,
        @JsonProperty("request_id") String requestId,
        @JsonProperty("country") String country) {
}
