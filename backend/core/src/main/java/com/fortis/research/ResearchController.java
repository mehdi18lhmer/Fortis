package com.fortis.research;

import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.fortis.common.security.CurrentUser;

/**
 * ARCHITECTURE.md §11.1, official price check of one of the user's subscriptions:
 *   GET  /v1/subscriptions/{id}/price-check   what is known now (404 if not the user's subscription)
 *   POST /v1/subscriptions/{id}/price-check   202: a check is queued, or joins one queued / answered
 *                                             recently; 429 after too many new checks in an hour
 */
@RestController
public class ResearchController {

    private final ResearchService service;
    private final CurrentUser currentUser;

    public ResearchController(ResearchService service, CurrentUser currentUser) {
        this.service = service;
        this.currentUser = currentUser;
    }

    @GetMapping("/v1/subscriptions/{id}/price-check")
    public PriceCheckView get(@PathVariable UUID id) {
        return service.view(currentUser.id(), id);
    }

    @PostMapping("/v1/subscriptions/{id}/price-check")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public PriceCheckView request(@PathVariable UUID id) {
        return service.request(currentUser.id(), id);
    }
}
