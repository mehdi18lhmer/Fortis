package com.fortis.recommendations;

import java.util.List;
import java.util.UUID;

import jakarta.validation.Valid;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.fortis.common.security.CurrentUser;

/**
 * STEP C — GET /v1/recommendations (ARCHITECTURE.md §11.1): the suggestions the app may show.
 *
 * Today this list is EMPTY by design: the value policy is a draft, so every recommendation is stored
 * as DRAFT (see RecommendationService). It fills up as soon as the team approves a policy version.
 */
@RestController
public class RecommendationController {

    private final RecommendationQueryRepository queries;
    private final FeedbackService feedback;
    private final CurrentUser currentUser;

    public RecommendationController(RecommendationQueryRepository queries, FeedbackService feedback,
            CurrentUser currentUser) {
        this.queries = queries;
        this.feedback = feedback;
        this.currentUser = currentUser;
    }

    @GetMapping("/v1/recommendations")
    public List<RecommendationView> list() {
        return queries.findPresented(currentUser.id());
    }

    /**
     * POST /v1/recommendations/{id}/feedback (§11.1): 201 with the stored feedback; 400 if invalid or
     * empty; 404 if the recommendation is not this user's or was never shown. Each call adds a row
     * (the user may change their mind; the newest is their current opinion).
     */
    @PostMapping("/v1/recommendations/{id}/feedback")
    @ResponseStatus(HttpStatus.CREATED)
    public FeedbackView feedback(@PathVariable UUID id, @Valid @RequestBody FeedbackRequest request) {
        return feedback.give(currentUser.id(), id, request);
    }
}
