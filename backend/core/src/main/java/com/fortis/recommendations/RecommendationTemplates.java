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

    public RecommendationDraft draft(ValueAssessResponse.Assessment a) {
        String sentence = switch (a.level()) {
            case "HIGH" -> HIGH;
            case "MODERATE" -> MODERATE;
            case "LOW" -> LOW;
            default -> INSUFFICIENT;
        };
        String action = switch (a.level()) {
            case "MODERATE", "LOW" -> REVIEW;
            default -> KEEP;
        };
        List<String> sentences = new ArrayList<>();
        sentences.add(sentence);
        if ("INSUFFICIENT_EVIDENCE".equals(a.level()) && (a.reasons().contains("QUESTIONNAIRE_MISSING")
                || a.reasons().contains("QUESTIONNAIRE_INCOMPLETE"))) {
            sentences.add(ASK_QUESTIONS);
        }
        String cost = a.reasons().contains("COST_UNAVAILABLE") ? COST_UNKNOWN : costSentence(a);
        if (cost != null) {
            sentences.add(cost);
        }
        if (a.provisional()) {
            sentences.add(PROVISIONAL);
        }
        List<String> reasons = new ArrayList<>(a.reasons());
        reasons.add(TEMPLATE_REASON);
        return new RecommendationDraft(action, String.join(" ", sentences), reasons);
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
