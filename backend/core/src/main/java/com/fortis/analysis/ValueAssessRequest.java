package com.fortis.analysis;

import java.util.List;

import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * STEP B — What Spring Boot sends to POST /v1/value/assess (ai/service/fortis_ai/api/value_wire.py).
 *
 * Per subscription: its RAW price (Python runs the Financial Analyzer itself — the policy never
 * trusts a cost computed elsewhere) and the user's latest questionnaire answers, if any.
 * Questionnaire NOTES are never sent: the policy does not use them and they stay in the backend.
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record ValueAssessRequest(String schemaVersion, String requestId, List<Item> items) {

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Item(String subscriptionId, Price price, Questionnaire questionnaire) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Price(String amount, String currency, String billingCycle) {
    }

    /** null fields = not answered (never a default score). */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Questionnaire(
            String responseId,
            String questionnaireVersion,
            Integer importance,
            Integer satisfaction,
            String affordability,
            String replaceability,
            String purpose) {
    }
}
