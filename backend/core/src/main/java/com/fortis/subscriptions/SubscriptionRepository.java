package com.fortis.subscriptions;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * STEP 4 — Storage for the canonical subscriptions table (database/migrations V1).
 *
 * State: a subscription created from a receipt the user confirmed starts as LIKELY.
 * Not CONFIRMED_BILLING: ARCHITECTURE.md §6 says "a receipt alone generally supports a billing
 * CLAIM", and §19.7 "invoice ≠ settled charge". Stronger states need stronger evidence later.
 */
@Repository
public class SubscriptionRepository {

    public static final String INITIAL_STATE = "LIKELY";

    private final JdbcClient jdbc;

    public SubscriptionRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Serializes receipt reconciliation for a user, including the first insert. */
    public void lockForReconciliation(UUID userId) {
        jdbc.sql("SELECT id FROM users WHERE id = :userId FOR NO KEY UPDATE")
                .param("userId", userId)
                .query(UUID.class)
                .single();
    }

    /**
     * The user's existing, still-active subscription for this merchant, if any.
     * "Reconcile" = a second Canva receipt updates the Canva subscription instead of creating a
     * second one (§19: duplicate event => single record).
     */
    public Optional<UUID> findActiveByMerchant(UUID userId, UUID merchantId) {
        return jdbc.sql("""
                        SELECT id FROM subscriptions
                         WHERE user_id = :userId AND merchant_id = :merchantId
                           AND state NOT IN ('CANCELLED_CONFIRMED', 'EXPIRED')
                         ORDER BY created_at, id
                         LIMIT 1
                        """)
                .param("userId", userId)
                .param("merchantId", merchantId)
                .query(UUID.class)
                .optional();
    }

    /** Creates a subscription. @return its id */
    public UUID insert(UUID userId, UUID merchantId, SubscriptionFields f, Instant now) {
        return jdbc.sql("""
                        INSERT INTO subscriptions (user_id, merchant_id, plan, amount, currency, billing_cycle,
                                                   next_renewal, next_renewal_basis, state, last_verified_at,
                                                   created_at, updated_at)
                        VALUES (:userId, :merchantId, :plan, :amount, :currency, :cycle,
                                :renewal, :basis, :state, :now, :now, :now)
                        RETURNING id
                        """)
                .param("userId", userId)
                .param("merchantId", merchantId)
                .param("plan", f.plan())
                .param("amount", f.amount())
                .param("currency", f.currency())
                .param("cycle", f.billingCycle())
                .param("renewal", f.renewalDate())
                .param("basis", f.renewalDateBasis())
                .param("state", INITIAL_STATE)
                .param("now", now.atOffset(ZoneOffset.UTC))
                .query(UUID.class)
                .single();
    }

    /**
     * Updates an existing subscription with newly confirmed evidence. Only fields the new evidence
     * KNOWS replace old values (COALESCE keeps the old value when the new one is null): an unknown
     * renewal date on a new receipt must not erase a known one.
     *
     * Amount and currency always change TOGETHER (both from the new evidence or both kept), so a
     * row can never mix a new amount with an old currency. The renewal date and its basis change
     * together too, for the same reason.
     *
     * LIMITATION (first slice): an OLDER receipt confirmed later can overwrite newer values. A
     * later version should compare the evidence dates.
     */
    public void updateFromEvidence(UUID userId, UUID subscriptionId, SubscriptionFields f, Instant now) {
        jdbc.sql("""
                        UPDATE subscriptions
                           SET plan = COALESCE(:plan, plan),
                               amount = CASE WHEN CAST(:amount AS numeric) IS NULL THEN amount ELSE :amount END,
                               currency = CASE WHEN CAST(:amount AS numeric) IS NULL THEN currency ELSE :currency END,
                               billing_cycle = COALESCE(:cycle, billing_cycle),
                               next_renewal_basis = CASE WHEN CAST(:renewal AS date) IS NULL THEN next_renewal_basis ELSE :basis END,
                               next_renewal = COALESCE(:renewal, next_renewal),
                               last_verified_at = :now,
                               updated_at = :now
                         WHERE id = :id AND user_id = :userId
                        """)
                .param("plan", f.plan())
                .param("amount", f.amount())
                .param("currency", f.currency())
                .param("cycle", f.billingCycle())
                .param("renewal", f.renewalDate())
                .param("basis", f.renewalDateBasis())
                .param("now", now.atOffset(ZoneOffset.UTC))
                .param("id", subscriptionId)
                .param("userId", userId)
                .update();
    }

    /**
     * Everything the analysis needs about one subscription (ARCHITECTURE.md §7.1 snapshot, minimal).
     *
     * @param evidenceIds the evidence rows that support it (sent as evidence_refs: ids only, never text)
     */
    public record ForAnalysis(
            UUID id,
            java.math.BigDecimal amount,
            String currency,
            String billingCycle,
            String state,
            java.time.LocalDate nextRenewal,
            String nextRenewalBasis,
            java.util.List<UUID> evidenceIds) {
    }

    /**
     * The user's subscriptions that can still renew (not cancelled/expired), oldest first.
     * Only THIS user's rows: the analysis request is built from them, so nothing of another
     * user can ever reach the Python service.
     */
    public java.util.List<ForAnalysis> findForAnalysis(UUID userId) {
        return jdbc.sql("""
                        SELECT s.id, s.amount, s.currency, s.billing_cycle, s.state, s.next_renewal,
                               s.next_renewal_basis,
                               ARRAY(SELECT e.id FROM evidence e
                                      WHERE e.user_id = s.user_id AND e.subscription_id = s.id
                                      ORDER BY e.captured_at, e.id) AS evidence_ids
                          FROM subscriptions s
                         WHERE s.user_id = :userId
                           AND s.state NOT IN ('CANCELLED_CONFIRMED', 'EXPIRED')
                         ORDER BY s.created_at, s.id
                        """)
                .param("userId", userId)
                .query((rs, n) -> new ForAnalysis(
                        rs.getObject("id", UUID.class),
                        rs.getBigDecimal("amount"),
                        rs.getString("currency"),
                        rs.getString("billing_cycle"),
                        rs.getString("state"),
                        rs.getObject("next_renewal", java.time.LocalDate.class),
                        rs.getString("next_renewal_basis"),
                        java.util.List.of((UUID[]) rs.getArray("evidence_ids").getArray())))
                .list();
    }

    /** The merchant and plan names of one subscription (for the Recommendation Agent's sentence). */
    public record Names(String merchant, String plan) {
    }

    /**
     * Merchant and plan names of this user's subscriptions, by subscription id. Only THIS user's rows.
     * Kept apart from findForAnalysis on purpose: names never go to /v1/analysis/run or /v1/value/assess,
     * only to the Recommendation Agent, which needs them to write a sentence (ADR 0012).
     */
    public java.util.Map<UUID, Names> namesForUser(UUID userId) {
        java.util.Map<UUID, Names> names = new java.util.LinkedHashMap<>();
        jdbc.sql("""
                        SELECT s.id, m.normalized_name AS merchant, s.plan
                          FROM subscriptions s
                          JOIN merchants m ON m.id = s.merchant_id
                         WHERE s.user_id = :userId
                        """)
                .param("userId", userId)
                .query(rs -> {
                    names.put(rs.getObject("id", UUID.class), new Names(rs.getString("merchant"), rs.getString("plan")));
                });
        return names;
    }

    /** True if this subscription exists AND belongs to this user. */
    public boolean existsForUser(UUID userId, UUID subscriptionId) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM subscriptions WHERE id = :id AND user_id = :userId)")
                .param("id", subscriptionId)
                .param("userId", userId)
                .query(Boolean.class)
                .single();
    }
}
