package com.fortis.discovery;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fortis.orchestration.Workflow;
import com.fortis.orchestration.Workflows;
import com.fortis.common.outbox.OutboxEvent;
import com.fortis.ingestion.EvidenceRepository;
import com.fortis.merchants.MerchantRepository;
import com.fortis.subscriptions.SubscriptionFields;
import com.fortis.subscriptions.SubscriptionRepository;
import com.fortis.subscriptions.SubscriptionChargeRepository;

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
    private final SubscriptionChargeRepository charges;
    private final EvidenceRepository evidence;
    private final Workflows workflows;
    private final Clock clock;

    public DiscoveryReviewService(DiscoveryCandidateRepository candidates, MerchantRepository merchants,
            SubscriptionRepository subscriptions, SubscriptionChargeRepository charges, EvidenceRepository evidence, Workflows workflows, Clock clock) {
        this.candidates = candidates;
        this.merchants = merchants;
        this.subscriptions = subscriptions;
        this.charges = charges;
        this.evidence = evidence;
        this.workflows = workflows;
        this.clock = clock;
    }

    /** The answer of a confirm: which subscription now holds it, and CONFIRMED or CORRECTED. */
    public record ConfirmResult(UUID subscriptionId, String reviewStatus) {
    }

    public List<DiscoveryCandidate> pending(UUID userId) {
        return candidates.findPending(userId);
    }

    @Transactional
    public ConfirmResult confirm(UUID userId, UUID candidateId, DiscoveryCorrections corrections) {
        DiscoveryCandidate candidate = candidates.lockForReview(userId, candidateId)
                .orElseThrow(DiscoveryNotFoundException::new);
        if (!candidate.isPending()) {
            throw new DiscoveryAlreadyReviewedException();
        }
        Map<String, String> merged = corrections.applyTo(candidate.fields());
        SubscriptionFields fields = SubscriptionFields.from(merged, corrections.renewalDate() != null);
        subscriptions.lockForReconciliation(userId);
        UUID merchantId = merchants.findOrCreate(fields.merchant());
        Instant now = clock.instant();
        UUID subscriptionId = subscriptions.findActiveByMerchant(userId, merchantId)
                .map(id -> {
                    subscriptions.updateFromEvidence(userId, id, fields, now);
                    return id;
                })
                .orElseGet(() -> subscriptions.insert(userId, merchantId, fields, now));
        evidence.linkSubscription(userId, candidate.evidenceId(), subscriptionId);
        charges.insertConfirmed(userId, subscriptionId, candidate.evidenceId(), merged.get("amount"),
                merged.get("currency"), merged.get("billing_cycle"), merged.get("charge_date"));
        String status = merged.equals(candidate.fields()) ? DiscoveryCandidate.CONFIRMED : DiscoveryCandidate.CORRECTED;
        candidates.markReviewed(userId, candidate.id(), status, subscriptionId, now);
        requestAnalysis(userId, candidate.evidenceId(), candidate.id(), status);
        return new ConfirmResult(subscriptionId, status);
    }

    /**
     * STEP A (already done) — asks for an analysis of the user's subscriptions, in the SAME
     * transaction as the confirm: if the confirm rolls back, so does this request. The key uses the
     * candidate id, so each confirm asks exactly once. AnalysisWorker does the work later.
     * The orchestrator closes the receipt workflow's USER_REVIEW gate and queues this job as its
     * ANALYSIS step (ARCHITECTURE.md §3.6).
     */
    void requestAnalysis(UUID userId, UUID evidenceId, UUID candidateId, String decision) {
        workflows.continueAfterUser(Workflow.RECEIPT, userId, evidenceId, decision, new OutboxEvent.New(
                "analysis:candidate-confirmed:" + candidateId,
                OutboxEvent.EventTypes.ANALYSIS_REQUESTED,
                userId,
                Map.of("userId", userId.toString(), "reason", "SUBSCRIPTION_CONFIRMED"), userId));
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
        workflows.continueAfterUser(Workflow.RECEIPT, userId, c.evidenceId(), DiscoveryCandidate.REJECTED, null);
    }
}
