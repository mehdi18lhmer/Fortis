package com.fortis.recommendations;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * What Python answers from POST /v1/recommendations/generate (ADR 0012; example:
 * docs/contracts/ai-api-v1/recommendations-generate/response-analysis-v1.json).
 *
 * Unknown fields are ignored: the contract may add optional fields without breaking the backend.
 * Nothing here is trusted as is: {@link RecommendationAgent} checks every item again before using it.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record RecommendationGenerateResponse(
        String schemaVersion,
        String requestId,
        String rulesVersion,
        List<Item> items,
        Agent agent) {

    public static final String VALIDATED = "VALIDATED";
    public static final String REJECTED = "REJECTED";

    /**
     * @param status           VALIDATED (Python's validators accepted it) or REJECTED (use the template)
     * @param action           KEEP or REVIEW when VALIDATED, else null
     * @param rejectionReasons safe codes such as UNGROUNDED_AMOUNT (never text from the model)
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Item(
            String subscriptionId,
            String status,
            String action,
            String explanation,
            List<String> factsUsed,
            List<String> allowedActions,
            List<String> rejectionReasons) {
    }

    /** Which model, prompt and agent produced the answer: stored for traceability (§6 schema rules). */
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Agent(String modelId, String promptVersion, String agentVersion, Integer latencyMs) {
    }
}
