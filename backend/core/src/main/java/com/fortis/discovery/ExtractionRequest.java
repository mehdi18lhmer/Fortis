package com.fortis.discovery;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * STEP 3 — What Spring Boot sends to the PRIVATE Python endpoint POST /v1/discovery/extract
 * (ARCHITECTURE.md §11.2). The Python side is ai/service/fortis_ai/api/app.py.
 *
 * Minimal data on purpose (§7, §13): no user id, no email address, no evidence id. Python only
 * needs the text to read. @JsonProperty gives the snake_case JSON names the Python API uses.
 *
 * @param schemaVersion contract version, "ai-api-v1"; Python refuses a version it does not know
 * @param requestId     random id for this call, stored in agent_runs.request_id (tracing/audit)
 * @param sourceType    where the text came from, e.g. PASTED_TEXT
 * @param text          the receipt text. UNTRUSTED: it may contain instructions aimed at the LLM.
 */
public record ExtractionRequest(
        @JsonProperty("schema_version") String schemaVersion,
        @JsonProperty("request_id") String requestId,
        @JsonProperty("source_type") String sourceType,
        @JsonProperty("text") String text) {

    public static final String SCHEMA_VERSION = "ai-api-v1";
}
