package com.fortis.discovery;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fortis.common.outbox.Outbox;
import com.fortis.common.outbox.OutboxEvent;
import com.fortis.ingestion.EvidenceRepository;
import com.fortis.merchants.MerchantRepository;
import com.fortis.subscriptions.SubscriptionFields;
import com.fortis.subscriptions.SubscriptionRepository;

/**
 * STEP 4 — The user reviews what the Discovery Agent proposed (ARCHITECTURE.md §3.1 step 5,
 * §8.1 "User confirms / corrects candidate", §18 step 5).
 *
 *   list    -> the user's PENDING proposals
 *   confirm -> (optionally corrected) proposal becomes a real subscription, in ONE transaction
 *   reject  -> "this is not a subscription", nothing is created
 */
@Service
public class DiscoveryReviewService {

    private final DiscoveryCandidateRepository candidates;
    private final MerchantRepository merchants;
    private final SubscriptionRepository subscriptions;
    private final EvidenceRepository evidence;
    private final Outbox outbox;
    private final Clock clock;

    public DiscoveryReviewService(DiscoveryCandidateRepository candidates, MerchantRepository merchants,
            SubscriptionRepository subscriptions, EvidenceRepository evidence, Outbox outbox, Clock clock) {
        this.candidates = candidates;
        this.merchants = merchants;
        this.subscriptions = subscriptions;
        this.evidence = evidence;
        this.outbox = outbox;
        this.clock = clock;
    }

    /** The answer of a confirm: which subscription now holds it, and CONFIRMED or CORRECTED. */
    public record ConfirmResult(UUID subscriptionId, String reviewStatus) {
    }

    public List<DiscoveryCandidate> pending(UUID userId) {
        return candidates.findPending(userId);
    }

    /**
     * TODO (you) — STEP 4: confirm a discovery and create/update the subscription, all in ONE
     * transaction.
     *
     * @Transactional means: Spring opens a database transaction before this method and COMMITS it
     * when the method returns normally. If ANY exception escapes, it ROLLS BACK every write made
     * inside — so we never end with a subscription whose candidate still says PENDING, or a
     * candidate that says CONFIRMED with no subscription. All or nothing.
     *
     * Plan (every tool you need is already a field of this class):
     *   1. DiscoveryCandidate c = candidates.lockForReview(userId, candidateId)
     *          .orElseThrow(DiscoveryNotFoundException::new);              // 404, also for another user's id
     *   2. if (!c.isPending()) throw new DiscoveryAlreadyReviewedException(); // 409 (double tap)
     *   3. Map<String, String> merged = corrections.applyTo(c.fields());
     *      boolean corrected = !merged.equals(c.fields());
     *   4. SubscriptionFields f = SubscriptionFields.from(merged, corrections.renewalDate() != null);
     *      // throws 400 if unusable. The second argument says WHO gave the renewal date: the user
     *      // (USER_PROVIDED) or the receipt (STATED_ON_EVIDENCE). Step A's reminders need it.
     *   5. UUID merchantId = merchants.findOrCreate(f.merchant());
     *   6. Instant now = clock.instant();
     *      Reconcile: look for subscriptions.findActiveByMerchant(userId, merchantId).
     *        found     -> subscriptions.updateFromEvidence(userId, thatId, f, now); use thatId
     *        not found -> UUID newId = subscriptions.insert(userId, merchantId, f, now); use newId
     *   7. evidence.linkSubscription(userId, c.evidenceId(), subscriptionId);
     *   8. String status = corrected ? DiscoveryCandidate.CORRECTED : DiscoveryCandidate.CONFIRMED;
     *      candidates.markReviewed(userId, c.id(), status, subscriptionId, now);
     *   9. requestAnalysis(userId, c.id());   // step A: costs + reminders for the new data
     *  10. return new ConfirmResult(subscriptionId, status);
     *
     * Test it with: ./mvnw test -Dtest=DiscoveryReviewIntegrationTest
     */
    @Transactional
    public ConfirmResult confirm(UUID userId, UUID candidateId, DiscoveryCorrections corrections) {
        throw new UnsupportedOperationException("TODO step 4: implement DiscoveryReviewService.confirm");
    }

    /**
     * STEP A (already done) — asks for an analysis of the user's subscriptions, in the SAME
     * transaction as the confirm: if the confirm rolls back, so does this request. The key uses the
     * candidate id, so each confirm asks exactly once. AnalysisWorker does the work later.
     */
    void requestAnalysis(UUID userId, UUID candidateId) {
        outbox.add(new OutboxEvent.New(
                "analysis:candidate-confirmed:" + candidateId,
                OutboxEvent.EventTypes.ANALYSIS_REQUESTED,
                userId,
                Map.of("userId", userId.toString(), "reason", "SUBSCRIPTION_CONFIRMED")));
    }

    /** "This is not a subscription." Same lock + checks as confirm, but nothing is created. */
    @Transactional
    public void reject(UUID userId, UUID candidateId) {
        DiscoveryCandidate c = candidates.lockForReview(userId, candidateId)
                .orElseThrow(DiscoveryNotFoundException::new);
        if (!c.isPending()) {
            throw new DiscoveryAlreadyReviewedException();
        }
        candidates.markReviewed(userId, c.id(), DiscoveryCandidate.REJECTED, null, clock.instant());
    }
}
