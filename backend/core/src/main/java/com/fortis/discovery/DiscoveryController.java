package com.fortis.discovery;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import jakarta.validation.Valid;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import com.fortis.common.security.CurrentUser;

/**
 * STEP 4 — Mobile API for reviewing discoveries (ARCHITECTURE.md §11.1):
 *
 *   GET  /v1/discoveries                -> the user's proposals waiting for review
 *   POST /v1/discoveries/{id}/confirm   -> body optional (corrections) -> 200 {subscriptionId, reviewStatus}
 *   POST /v1/discoveries/{id}/reject    -> 200 {reviewStatus: "REJECTED"}
 *
 * Errors (ApiExceptionHandler): 404 unknown id (or another user's), 409 already reviewed,
 * 400 invalid corrections or unusable final fields, 401 not logged in.
 */
@RestController
public class DiscoveryController {

    private final DiscoveryReviewService reviews;
    private final CurrentUser currentUser;

    public DiscoveryController(DiscoveryReviewService reviews, CurrentUser currentUser) {
        this.reviews = reviews;
        this.currentUser = currentUser;
    }

    /**
     * What the app shows on a "Is this your subscription?" card. The JSON uses the app's camelCase
     * names (billingCycle), not the database's snake_case ones.
     */
    public record DiscoveryView(
            UUID id,
            UUID evidenceId,
            Map<String, String> fields,
            Map<String, String> evidenceQuotes,
            List<String> unknownFields,
            String quality,
            String reviewStatus,
            Instant createdAt) {

        static DiscoveryView from(DiscoveryCandidate c) {
            return new DiscoveryView(c.id(), c.evidenceId(), camel(c.fields()), camel(c.quotes()),
                    c.unknownFields().stream().map(DiscoveryView::camel).toList(),
                    c.quality(), c.reviewStatus(), c.createdAt());
        }

        private static Map<String, String> camel(Map<String, String> map) {
            var out = new java.util.LinkedHashMap<String, String>();
            map.forEach((k, v) -> out.put(camel(k), v));
            return out;
        }

        private static String camel(String snake) {
            return switch (snake) {
                case DiscoveryFields.BILLING_CYCLE -> "billingCycle";
                case DiscoveryFields.RENEWAL_DATE -> "renewalDate";
                default -> snake;
            };
        }
    }

    public record ReviewResult(UUID subscriptionId, String reviewStatus) {
    }

    @GetMapping("/v1/discoveries")
    public List<DiscoveryView> pending() {
        return reviews.pending(currentUser.id()).stream().map(DiscoveryView::from).toList();
    }

    @PostMapping("/v1/discoveries/{id}/confirm")
    public ReviewResult confirm(@PathVariable UUID id,
            @Valid @RequestBody(required = false) DiscoveryCorrections corrections) {
        var result = reviews.confirm(currentUser.id(), id, corrections == null ? DiscoveryCorrections.NONE : corrections);
        return new ReviewResult(result.subscriptionId(), result.reviewStatus());
    }

    @PostMapping("/v1/discoveries/{id}/reject")
    public ReviewResult reject(@PathVariable UUID id) {
        reviews.reject(currentUser.id(), id);
        return new ReviewResult(null, DiscoveryCandidate.REJECTED);
    }
}
