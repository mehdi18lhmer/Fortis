package com.fortis.research;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * The AI service's news answer (ADR 0018). Every item passed the AI service's checks: its URL came from the search, on
 * the provider's own domains or the news-site allowlist; its quote is in that result; the provider is named; the
 * publication date is the search result's own and recent. The backend checks the shape again before storing.
 *
 * @param status COMPLETED or NO_FINDINGS
 */
public record NewsResponse(
        @JsonProperty("schema_version") String schemaVersion,
        @JsonProperty("request_id") String requestId,
        @JsonProperty("status") String status,
        @JsonProperty("items") List<Item> items,
        @JsonProperty("sources_version") String sourcesVersion,
        @JsonProperty("searches") int searches,
        @JsonProperty("dropped") List<String> dropped,
        @JsonProperty("agent") LookupResponse.Agent agent) {

    /** @param official on the provider's own domains (its newsroom), else an allowlisted news site */
    public record Item(
            @JsonProperty("title") String title,
            @JsonProperty("url") String url,
            @JsonProperty("source_domain") String sourceDomain,
            @JsonProperty("official") boolean official,
            @JsonProperty("published_on") String publishedOn,
            @JsonProperty("topic") String topic,
            @JsonProperty("quote") String quote) {
    }
}
