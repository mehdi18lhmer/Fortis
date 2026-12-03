package com.fortis.questionnaire;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * STEP B — The body of PUT /v1/subscriptions/{id}/questionnaire (ARCHITECTURE.md §9.1, §11.1).
 *
 * Every answer is optional: null = "not answered", NEVER a default score. With fewer than the
 * four core answers (importance, satisfaction, affordability, replaceability) the policy honestly
 * answers INSUFFICIENT_EVIDENCE.
 *
 * The rules match the CHECK constraints of questionnaire_responses (V3) and the Python schema, so a
 * bad value is refused here with a clear 400 instead of failing deeper down.
 *
 * @param importance     1 (not important) .. 5 (very important)
 * @param satisfaction   1 (unhappy) .. 5 (very happy)
 * @param affordability  COMFORTABLE, MANAGEABLE, STRETCH or UNAFFORDABLE
 * @param replaceability how hard it would be to replace: EASY, MODERATE or HARD
 * @param purpose        PERSONAL, HOUSEHOLD, WORK, STUDY or OTHER (context only, not scored)
 * @param notes          free text for the user. Stored, never scored, never sent to Python or an LLM.
 */
public record QuestionnaireAnswers(
        @Min(value = 1, message = "importance must be 1 to 5") @Max(value = 5, message = "importance must be 1 to 5")
        Integer importance,
        @Min(value = 1, message = "satisfaction must be 1 to 5") @Max(value = 5, message = "satisfaction must be 1 to 5")
        Integer satisfaction,
        @Pattern(regexp = "^(COMFORTABLE|MANAGEABLE|STRETCH|UNAFFORDABLE)$",
                message = "affordability must be COMFORTABLE, MANAGEABLE, STRETCH or UNAFFORDABLE")
        String affordability,
        @Pattern(regexp = "^(EASY|MODERATE|HARD)$", message = "replaceability must be EASY, MODERATE or HARD")
        String replaceability,
        @Pattern(regexp = "^(PERSONAL|HOUSEHOLD|WORK|STUDY|OTHER)$",
                message = "purpose must be PERSONAL, HOUSEHOLD, WORK, STUDY or OTHER")
        String purpose,
        @Size(max = 2000, message = "notes must be at most 2000 characters")
        String notes) {
}
