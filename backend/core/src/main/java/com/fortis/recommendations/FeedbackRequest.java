package com.fortis.recommendations;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * The body of POST /v1/recommendations/{id}/feedback (ARCHITECTURE.md §11.1, §12 "mark
 * helpful/not helpful, correct"). Every field is optional, but at least one must be given.
 *
 * Feedback is the user's OPINION. It is stored as a signal and never changes anything else: a
 * correctedValueLevel does NOT change the stored value assessment (§19.9: labels come only from the
 * versioned policy), and userReportedAction CANCELLED_REPORTED is what the user says, not a confirmed
 * cancellation (§19.7).
 *
 * @param helpfulness         1 (not helpful) .. 5 (very helpful)
 * @param correctedValueLevel the level the user thinks is right: HIGH, MODERATE or LOW
 * @param userReportedAction  what the user says they did: KEPT, REVIEWED, DOWNGRADED, CANCEL_REQUESTED,
 *                            CANCELLED_REPORTED, REPLACED, NO_ACTION or OTHER
 * @param comments            free text for the team. Stored, never sent to an LLM, never logged.
 */
public record FeedbackRequest(
        @Min(value = 1, message = "helpfulness must be 1 to 5") @Max(value = 5, message = "helpfulness must be 1 to 5")
        Integer helpfulness,
        @Pattern(regexp = "^(HIGH|MODERATE|LOW)$", message = "correctedValueLevel must be HIGH, MODERATE or LOW")
        String correctedValueLevel,
        @Pattern(regexp = "^(KEPT|REVIEWED|DOWNGRADED|CANCEL_REQUESTED|CANCELLED_REPORTED|REPLACED|NO_ACTION|OTHER)$",
                message = "userReportedAction must be KEPT, REVIEWED, DOWNGRADED, CANCEL_REQUESTED, CANCELLED_REPORTED,"
                        + " REPLACED, NO_ACTION or OTHER")
        String userReportedAction,
        @Size(max = 2000, message = "comments must be at most 2000 characters")
        String comments) {

    /** An empty feedback says nothing: refuse it (400) instead of storing an empty row. */
    @AssertTrue(message = "give at least one of helpfulness, correctedValueLevel, userReportedAction or comments")
    public boolean isNotEmpty() {
        return helpfulness != null || correctedValueLevel != null || userReportedAction != null
                || (comments != null && !comments.isBlank());
    }
}
