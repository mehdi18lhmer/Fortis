package com.fortis.recommendations;

import java.util.ArrayList;
import java.util.List;

import org.springframework.stereotype.Component;

import com.fortis.analysis.ValueAssessResponse;

/**
 * STEP B — The deterministic template that turns a value assessment into a suggestion
 * (ARCHITECTURE.md §10 "If the LLM is unavailable, use deterministic templates", §18 step 8
 * "produce a deterministic template recommendation").
 *
 * The Recommendation Agent (LLM) comes later. Until then, this template is the whole
 * recommendation, so it follows the strictest rules:
 *   - it only says what our data shows (the level, the cost the policy saw, the user's own answers);
 *   - it never proposes cancellation: LOW means "review", never "cancel" (§9.2, §19.10);
 *   - it never names an alternative or a cheaper plan (that needs verified research, §19.11).
 *
 * Pure function: tested in RecommendationTemplatesTest.
 */
@Component
public class RecommendationTemplates {

    public static final String KEEP = "KEEP";
    public static final String REVIEW = "REVIEW";
    public static final String TEMPLATE_REASON = "DETERMINISTIC_TEMPLATE";

    /**
     * TODO (you) — STEP B1: build the suggestion for one assessment.
     *
     * Action, by a.level():
     *   INSUFFICIENT_EVIDENCE -> KEEP     (no change suggested: we do not know enough)
     *   HIGH                  -> KEEP
     *   MODERATE              -> REVIEW
     *   LOW                   -> REVIEW   (NEVER a cancellation)
     *
     * Explanation: start with the sentence for the level, then add the optional sentences, in
     * this order, each separated by one space:
     *   1. level sentence (use the constants below: INSUFFICIENT, HIGH, MODERATE, LOW)
     *   2. if INSUFFICIENT_EVIDENCE and the reasons contain QUESTIONNAIRE_MISSING or
     *      QUESTIONNAIRE_INCOMPLETE -> ASK_QUESTIONS
     *   3. if the reasons contain COST_UNAVAILABLE -> COST_UNKNOWN
     *      else if costSentence(a) is not null -> costSentence(a)
     *   4. if a.provisional() -> PROVISIONAL
     *   (Tip: collect the sentences in a List<String>, then String.join(" ", list).)
     *
     * Reason codes: a copy of a.reasons() with TEMPLATE_REASON added at the end.
     *
     * Return new RecommendationDraft(action, explanation, reasonCodes).
     *
     * Test it with: ./mvnw test -Dtest=RecommendationTemplatesTest
     */
    public RecommendationDraft draft(ValueAssessResponse.Assessment a) {
        List<String> reasons = a.reasons() == null ? List.of() : a.reasons();

        // 1. One safe action and one opening sentence per level. LOW is REVIEW, never a cancellation.
        //    An unknown level is refused: better no suggestion than a wrong one.
        String action;
        String levelSentence;
        switch (a.level()) {
            case "INSUFFICIENT_EVIDENCE" -> { action = KEEP; levelSentence = INSUFFICIENT; }
            case "HIGH" -> { action = KEEP; levelSentence = HIGH; }
            case "MODERATE" -> { action = REVIEW; levelSentence = MODERATE; }
            case "LOW" -> { action = REVIEW; levelSentence = LOW; }
            default -> throw new IllegalArgumentException("Unknown value level: " + a.level());
        }

        List<String> sentences = new ArrayList<>();
        sentences.add(levelSentence);

        // 2. Not enough evidence because the questions were not answered -> tell the user how to fix it.
        if ("INSUFFICIENT_EVIDENCE".equals(a.level())
                && (reasons.contains("QUESTIONNAIRE_MISSING") || reasons.contains("QUESTIONNAIRE_INCOMPLETE"))) {
            sentences.add(ASK_QUESTIONS);
        }

        // 3. The cost: say honestly when it is unknown (never show it as 0).
        String cost = costSentence(a);
        if (reasons.contains("COST_UNAVAILABLE")) {
            sentences.add(COST_UNKNOWN);
        } else if (cost != null) {
            sentences.add(cost);
        }

        // 4. Provisional = no usage data was used; the user must know that.
        if (a.provisional()) {
            sentences.add(PROVISIONAL);
        }

        // Reason codes: the policy's reasons, plus a marker that a template (not an LLM) wrote this.
        List<String> reasonCodes = new ArrayList<>(reasons);
        reasonCodes.add(TEMPLATE_REASON);

        return new RecommendationDraft(action, String.join(" ", sentences), List.copyOf(reasonCodes));
    }

    // --- the sentences (already written; keep them short, factual and calm) ---------------------

    static final String INSUFFICIENT = "We don't know enough yet to suggest a change.";
    static final String HIGH = "You told us this subscription is important to you and you are happy with it.";
    static final String MODERATE = "Your answers about this subscription are mixed, so it may be worth a quick review.";
    static final String LOW = "Your answers suggest this subscription gives you little value for its cost."
            + " You may want to review it. Nothing is cancelled automatically.";
    static final String ASK_QUESTIONS = "Answer a few short questions about it to get a suggestion.";
    static final String COST_UNKNOWN = "Its price is not known yet.";
    static final String PROVISIONAL = "This is provisional: no usage data was used.";

    /** "It costs about 79.99 MAD per month." — or null when the policy saw no monthly cost. */
    static String costSentence(ValueAssessResponse.Assessment a) {
        var f = a.financial();
        if (f == null || f.monthlyEquivalentDisplay() == null || f.currency() == null) {
            return null;
        }
        return "It costs about " + f.monthlyEquivalentDisplay() + " " + f.currency() + " per month.";
    }
}
