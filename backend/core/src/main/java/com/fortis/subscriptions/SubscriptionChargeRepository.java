package com.fortis.subscriptions;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import com.fortis.discovery.DiscoveryFields;

/** Persists only explicitly confirmed, well-formed payment claims from owned evidence. */
@Repository
public class SubscriptionChargeRepository {

    private final JdbcClient jdbc;

    public SubscriptionChargeRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public boolean insertConfirmed(UUID userId, UUID subscriptionId, UUID evidenceId, String amount,
            String currency, String billingCycle, String chargeDate) {
        if (userId == null || subscriptionId == null || evidenceId == null || amount == null
                || currency == null || chargeDate == null) {
            return false;
        }

        final BigDecimal parsedAmount;
        final LocalDate parsedDate;
        try {
            parsedAmount = new BigDecimal(amount);
            parsedDate = LocalDate.parse(chargeDate);
        } catch (NumberFormatException | DateTimeParseException invalid) {
            return false;
        }
        int integerDigits = parsedAmount.precision() - parsedAmount.scale();
        if (parsedAmount.signum() < 0 || parsedAmount.scale() > 4 || integerDigits > 15
                || !currency.matches("[A-Z]{3}")
                || (billingCycle != null && !DiscoveryFields.BILLING_CYCLES.contains(billingCycle))) {
            return false;
        }

        return jdbc.sql("""
                        INSERT INTO subscription_charges
                               (user_id, subscription_id, evidence_id, amount, currency, billing_cycle, charged_at)
                        SELECT :userId, :subscriptionId, e.id, :amount, :currency, :cycle, :chargedAt
                          FROM evidence e
                         WHERE e.user_id=:userId AND e.id=:evidenceId
                           AND e.subscription_id=:subscriptionId
                        ON CONFLICT (user_id, evidence_id) WHERE evidence_id IS NOT NULL DO NOTHING
                        """)
                .param("userId", userId)
                .param("subscriptionId", subscriptionId)
                .param("evidenceId", evidenceId)
                .param("amount", parsedAmount)
                .param("currency", currency)
                .param("cycle", billingCycle)
                .param("chargedAt", parsedDate)
                .update() == 1;
    }
}
