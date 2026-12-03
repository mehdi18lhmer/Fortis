package com.fortis.analysis;

import java.util.List;

import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * STEP B — What Python answers from POST /v1/value/assess (ARCHITECTURE.md §9.2).
 *
 * The level comes ONLY from the versioned Python policy; nothing in Java (and no LLM, ever) may
 * change it (§19.9). While policyStatus is "DRAFT" the rubric is not approved for users.
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record ValueAssessResponse(
        String schemaVersion,
        String requestId,
        String policyVersion,
        String policyStatus,
        List<Assessment> assessments) {

    /**
     * @param level            HIGH, MODERATE, LOW or INSUFFICIENT_EVIDENCE
     * @param evidenceQuality  COMPLETE, PARTIAL or INSUFFICIENT
     * @param usageMissing     true = no usage data was used (§9.3)
     * @param provisional      true = a label made from partial evidence
     * @param reasons          reason codes, e.g. POLICY_DRAFT, QUESTIONNAIRE_MISSING, STRONG_DECLARED_VALUE
     * @param financial        the cost the policy saw; null if the price was unusable
     */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Assessment(
            String subscriptionId,
            String level,
            String evidenceQuality,
            boolean usageMissing,
            boolean provisional,
            String policyVersion,
            String policyStatus,
            List<String> reasons,
            Financial financial) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Financial(String status, String currency, String billingCycle, String monthlyEquivalentDisplay) {
    }
}
