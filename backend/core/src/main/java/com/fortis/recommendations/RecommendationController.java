package com.fortis.recommendations;

import java.util.List;

import org.springframework.web.bind.annotation.GetMapping;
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
    private final CurrentUser currentUser;

    public RecommendationController(RecommendationQueryRepository queries, CurrentUser currentUser) {
        this.queries = queries;
        this.currentUser = currentUser;
    }

    @GetMapping("/v1/recommendations")
    public List<RecommendationView> list() {
        return queries.findPresented(currentUser.id());
    }
}
