package com.fortis.recommendations;

import java.time.Clock;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The user's judgment of a suggestion (ARCHITECTURE.md §11.1, §12). Stored only: it changes no
 * recommendation, no value assessment and no subscription (§4 "user feedback ... does not
 * automatically overwrite source evidence").
 */
@Service
public class FeedbackService {

    private final FeedbackRepository feedback;
    private final Clock clock;

    public FeedbackService(FeedbackRepository feedback, Clock clock) {
        this.feedback = feedback;
        this.clock = clock;
    }

    /** @throws RecommendationNotFoundException if it is not this user's, or was never shown (DRAFT) */
    @Transactional
    public FeedbackView give(UUID userId, UUID recommendationId, FeedbackRequest request) {
        if (!feedback.isVisibleToUser(userId, recommendationId)) {
            throw new RecommendationNotFoundException();
        }
        return feedback.insert(userId, recommendationId, request, clock.instant());
    }
}
