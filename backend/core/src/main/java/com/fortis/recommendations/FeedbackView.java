package com.fortis.recommendations;

import java.time.Instant;
import java.util.UUID;

/** One stored feedback (a row of recommendation_feedback, V4). */
public record FeedbackView(
        UUID id,
        UUID recommendationId,
        Integer helpfulness,
        String correctedValueLevel,
        String userReportedAction,
        String comments,
        Instant createdAt) {
}
