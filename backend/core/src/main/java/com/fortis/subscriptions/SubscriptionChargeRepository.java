package com.fortis.subscriptions;

import java.time.LocalDate;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Persists only amounts and charge dates explicitly stated on a user-confirmed receipt. */
@Repository
public class SubscriptionChargeRepository {

    private final JdbcClient jdbc;

    public SubscriptionChargeRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public boolean insertConfirmed(UUID userId, UUID subscriptionId, UUID evidenceId, String amount,
            String currency, String billingCycle, String chargeDate) {
        if (amount == null || currency == null || chargeDate == null) {
            return false;
        }
        return jdbc.sql("""
                        INSERT INTO subscription_charges
                               (user_id, subscription_id, evidence_id, amount, currency, billing_cycle, charged_at)
                        VALUES (:userId, :subscriptionId, :evidenceId, :amount, :currency, :cycle, :chargedAt)
                        ON CONFLICT (user_id, evidence_id) WHERE evidence_id IS NOT NULL DO NOTHING
                        """)
                .param("userId", userId)
                .param("subscriptionId", subscriptionId)
                .param("evidenceId", evidenceId)
                .param("amount", new java.math.BigDecimal(amount))
                .param("currency", currency)
                .param("cycle", billingCycle)
                .param("chargedAt", LocalDate.parse(chargeDate))
                .update() == 1;
    }
}
