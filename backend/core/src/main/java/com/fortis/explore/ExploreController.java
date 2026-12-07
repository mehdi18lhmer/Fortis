package com.fortis.explore;

import jakarta.validation.Valid;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.RestController;

import com.fortis.common.security.CurrentUser;

/**
 * GET /v1/explore/services (ARCHITECTURE.md §11.1): browse the curated services Fortis supports.
 *
 * Example: /v1/explore/services?country=MA&category=Productivity&q=canva&lang=fr&page=0&size=20
 * 200 with a page (possibly empty); 400 if a filter is invalid (every bad one listed); 401 without login.
 */
@RestController
public class ExploreController {

    private final ExploreService explore;
    private final CurrentUser currentUser;

    public ExploreController(ExploreService explore, CurrentUser currentUser) {
        this.explore = explore;
        this.currentUser = currentUser;
    }

    @GetMapping("/v1/explore/services")
    public ExplorePage services(@Valid @ModelAttribute ExploreQuery query) {
        return explore.explore(currentUser.id(), query);
    }
}
