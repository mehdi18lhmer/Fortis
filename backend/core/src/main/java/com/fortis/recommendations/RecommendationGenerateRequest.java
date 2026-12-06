package com.fortis.recommendations;

import java.time.LocalDate;
import java.util.List;

import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * What Spring Boot sends to POST /v1/recommendations/generate on the private Python service
 * (ai/service/fortis_ai/api/recommendation_wire.py, ADR 0012; example:
 * docs/contracts/ai-api-v1/recommendations-generate/request-analysis-v1.json).
 *
 * Python refuses unknown fields, so this record has exactly the contract's fields. There is NO user id,
 * e-mail or questionnaire note here. The subscription ids are only used to match the answer: Python
 * replaces them with opaque keys before anything reaches the model.
 *
 * @param includesAllSubscriptions true only when {@code items} are ALL the user's subscriptions in this
 *                                 analysis run; the model then may see the monthly total (ADR 0014 §3)
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record RecommendationGenerateRequest(
        String schemaVersion,
        String requestId,
        LocalDate asOf,
        boolean includesAllSubscriptions,
        List<Item> items) {

    public static final String SCHEMA_VERSION = "ai-api-v1";

    /**
     * One subscription. {@code priceCheck} and {@code usage} are always null in V1: the price-check
     * rounding rule is not agreed yet (ADR 0014 §6) and there is no approved usage-coverage policy.
     */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Item(
            String subscriptionId,
            String merchant,
            String plan,
            String state,
            Price price,
            Assessment assessment,
            Questionnaire questionnaire,
            Renewal renewal,
            Object priceCheck,
            Object usage) {
    }

    /** The RAW price, exactly as sent to /v1/value/assess. Python recomputes the monthly cost itself. */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Price(String amount, String currency, String billingCycle) {
    }

    /** The assessment the backend stores in this same run (never changed by Python or the model). */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Assessment(
            String level,
            String evidenceQuality,
            boolean provisional,
            boolean usageMissing,
            String policyVersion,
            List<String> reasons) {
    }

    /** The latest answers: scores and enums only, never the notes. null fields = not answered. */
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

    /** A renewal date we can back up, with where it came from. Python drops ESTIMATED or past dates. */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Renewal(LocalDate nextRenewal, String basis) {
    }
}
