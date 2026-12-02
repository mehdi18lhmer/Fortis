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
                                                   next_renewal, state, last_verified_at, created_at, updated_at)
                        VALUES (:userId, :merchantId, :plan, :amount, :currency, :cycle,
                                :renewal, :state, :now, :now, :now)
                        RETURNING id
                        """)
                .param("userId", userId)
                .param("merchantId", merchantId)
                .param("plan", f.plan())
                .param("amount", f.amount())
                .param("currency", f.currency())
                .param("cycle", f.billingCycle())
                .param("renewal", f.renewalDate())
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
     * row can never mix a new amount with an old currency.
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
                .param("now", now.atOffset(ZoneOffset.UTC))
                .param("id", subscriptionId)
                .param("userId", userId)
                .update();
    }
}
