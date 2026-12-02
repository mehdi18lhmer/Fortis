package com.fortis.recommendations;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.fortis.analysis.ValueAssessResponse;

/**
 * STEP B — Unit tests for your TODO in RecommendationTemplates.draft().
 * Run only this class: ./mvnw test -Dtest=RecommendationTemplatesTest
 */
class RecommendationTemplatesTest {

    private final RecommendationTemplates templates = new RecommendationTemplates();

    private static final ValueAssessResponse.Financial COST =
            new ValueAssessResponse.Financial("COMPUTED", "MAD", "MONTHLY", "79.99");

    private static ValueAssessResponse.Assessment assessment(String level, boolean provisional,
            ValueAssessResponse.Financial financial, String... reasons) {
        return new ValueAssessResponse.Assessment("sub-1", level, provisional ? "PARTIAL" : "INSUFFICIENT", true,
                provisional, "value-v1-draft", "DRAFT", List.of(reasons), financial);
    }

    @ParameterizedTest(name = "{0} -> {1}")
    @CsvSource({
            "INSUFFICIENT_EVIDENCE, KEEP",
            "HIGH, KEEP",
            "MODERATE, REVIEW",
            "LOW, REVIEW", // never a cancellation
    })
    void eachLevelHasOneSafeAction(String level, String action) {
        assertThat(templates.draft(assessment(level, false, COST, "POLICY_DRAFT")).action()).isEqualTo(action);
    }

    @Test
    void noAnswersYetAsksTheQuestionsAndStatesTheCost() {
        var draft = templates.draft(assessment("INSUFFICIENT_EVIDENCE", false, COST, "POLICY_DRAFT", "QUESTIONNAIRE_MISSING", "USAGE_MISSING"));

        assertThat(draft.explanation()).isEqualTo(
                "We don't know enough yet to suggest a change."
                        + " Answer a few short questions about it to get a suggestion."
                        + " It costs about 79.99 MAD per month.");
        assertThat(draft.reasonCodes()).containsExactly("POLICY_DRAFT", "QUESTIONNAIRE_MISSING", "USAGE_MISSING",
                "DETERMINISTIC_TEMPLATE");
    }

    @Test
    void anUnknownCostIsSaidHonestlyNeverAsZero() {
        var draft = templates.draft(assessment("INSUFFICIENT_EVIDENCE", false,
                new ValueAssessResponse.Financial("UNKNOWN_AMOUNT", null, "MONTHLY", null), "POLICY_DRAFT", "COST_UNAVAILABLE"));

        assertThat(draft.explanation()).isEqualTo("We don't know enough yet to suggest a change. Its price is not known yet.");
        assertThat(draft.explanation()).doesNotContain("0.00");
    }

    @Test
    void aProvisionalHighSaysSo() {
        var draft = templates.draft(assessment("HIGH", true, COST, "POLICY_DRAFT", "USAGE_MISSING", "STRONG_DECLARED_VALUE"));

        assertThat(draft.explanation()).isEqualTo(
                "You told us this subscription is important to you and you are happy with it."
                        + " It costs about 79.99 MAD per month."
                        + " This is provisional: no usage data was used.");
    }

    @Test
    void lowNeverMentionsCancellingForTheUser() {
        var draft = templates.draft(assessment("LOW", false, COST, "POLICY_DRAFT", "LOW_DECLARED_VALUE"));

        assertThat(draft.explanation()).startsWith("Your answers suggest this subscription gives you little value")
                .contains("Nothing is cancelled automatically.");
        assertThat(draft.action()).isNotEqualTo("CONSIDER_CANCELLATION");
    }

    @Test
    void withoutAFinancialResultThereIsNoCostSentence() {
        var draft = templates.draft(assessment("MODERATE", false, null, "POLICY_DRAFT"));
        assertThat(draft.explanation()).isEqualTo(RecommendationTemplates.MODERATE);
    }
}
