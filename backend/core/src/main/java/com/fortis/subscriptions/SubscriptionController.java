package com.fortis.subscriptions;

import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import com.fortis.analysis.PolicyApprovals;
import com.fortis.analysis.ValueAssessmentRepository;
import com.fortis.analysis.ValueAssessmentView;
import com.fortis.common.security.CurrentUser;
import com.fortis.users.UserRepository;

/**
 * STEP C — The app reads subscriptions here (ARCHITECTURE.md §11.1, §18 step 9):
 *
 *   GET /v1/subscriptions                         -> the cards, soonest renewal first
 *   GET /v1/subscriptions/{id}                    -> one card (404 if not this user's)
 *   GET /v1/subscriptions/{id}/evidence           -> its evidence, quotes only, never raw text
 *   GET /v1/subscriptions/{id}/value-assessment   -> newest assessment, label withheld if not approved
 *   GET /v1/subscriptions/overlaps                -> subscriptions that may do the same job (Overlaps)
 *
 * There is NO "POST /v1/subscriptions": a subscription only comes from confirmed evidence (§11.1
 * "Do not let a public POST /v1/subscriptions silently masquerade as evidence-backed discovery").
 */
@RestController
public class SubscriptionController {

    private final SubscriptionQueryRepository queries;
    private final SubscriptionRepository subscriptions;
    private final ValueAssessmentRepository assessments;
    private final PolicyApprovals approvals;
    private final UserRepository users;
    private final CurrentUser currentUser;
    private final Clock clock;

    public SubscriptionController(SubscriptionQueryRepository queries, SubscriptionRepository subscriptions,
            ValueAssessmentRepository assessments, PolicyApprovals approvals, UserRepository users,
            CurrentUser currentUser, Clock clock) {
        this.queries = queries;
        this.subscriptions = subscriptions;
        this.assessments = assessments;
        this.approvals = approvals;
        this.users = users;
        this.currentUser = currentUser;
        this.clock = clock;
    }

    @GetMapping("/v1/subscriptions")
    public List<SubscriptionView> list() {
        UUID userId = currentUser.id();
        return queries.findAll(userId, today(userId));
    }

    /** What {@code GET /v1/subscriptions/overlaps} returns: the groups, and the category list they came from. */
    public record OverlapsView(String mappingVersion, List<Overlaps.Overlap> overlaps) {
    }

    @GetMapping("/v1/subscriptions/overlaps")
    public OverlapsView overlaps() {
        UUID userId = currentUser.id();
        return new OverlapsView(ServiceCategories.VERSION, Overlaps.find(queries.findAll(userId, today(userId))));
    }

    @GetMapping("/v1/subscriptions/{id}")
    public SubscriptionView one(@PathVariable UUID id) {
        UUID userId = currentUser.id();
        return queries.findOne(userId, id, today(userId)).orElseThrow(SubscriptionNotFoundException::new);
    }

    @GetMapping("/v1/subscriptions/{id}/evidence")
    public List<SubscriptionQueryRepository.EvidenceView> evidence(@PathVariable UUID id) {
        UUID userId = requireOwned(id);
        return queries.evidence(userId, id);
    }

    @GetMapping("/v1/subscriptions/{id}/value-assessment")
    public ValueAssessmentView valueAssessment(@PathVariable UUID id) {
        UUID userId = requireOwned(id);
        return assessments.latest(userId, id)
                .map(row -> ValueAssessmentView.from(row, approvals.approvedVersions()))
                .orElse(ValueAssessmentView.notAssessed(id));
    }

    /** 404 unless the subscription is the caller's. @return the caller's id */
    private UUID requireOwned(UUID subscriptionId) {
        UUID userId = currentUser.id();
        if (!subscriptions.existsForUser(userId, subscriptionId)) {
            throw new SubscriptionNotFoundException();
        }
        return userId;
    }

    /** "Today" in the user's own time zone (a reminder for today in Casablanca is still upcoming). */
    private LocalDate today(UUID userId) {
        return LocalDate.now(clock.withZone(users.timeZone(userId)));
    }
}
