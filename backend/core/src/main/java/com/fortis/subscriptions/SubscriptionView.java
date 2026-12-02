package com.fortis.subscriptions;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/**
 * STEP C — One subscription card, as the app reads it (ARCHITECTURE.md §12 "My Subscriptions":
 * merchant/plan/price/cycle, source and confidence labels, status; §18 step 10).
 *
 * Every field says honestly what we know. null always means "unknown", never 0 or "none".
 *
 * @param price             what the evidence says was billed (original currency and cycle, §19.8)
 * @param monthlyEquivalent from the latest analysis; null if not computed (unknown amount or cycle)
 * @param nextRenewal       null if unknown
 * @param nextRenewalBasis  STATED_ON_EVIDENCE, USER_PROVIDED, ESTIMATED, or null (not recorded)
 * @param state             LIKELY, CONFIRMED_BILLING, … (§6) — a confirmed receipt is a CLAIM: LIKELY
 * @param evidenceCount     how many evidence rows support it
 * @param nextReminder      the next queued or sent reminder, if any
 * @param usageCoverage     §7.2 label: NONE_CONNECTED when no device shares usage (never "0 hours")
 */
public record SubscriptionView(
        UUID id,
        String merchant,
        String plan,
        Price price,
        Amount monthlyEquivalent,
        LocalDate nextRenewal,
        String nextRenewalBasis,
        String state,
        int evidenceCount,
        Instant lastVerifiedAt,
        Reminder nextReminder,
        String usageCoverage) {

    /** @param amount null when unknown */
    public record Price(String amount, String currency, String billingCycle) {
    }

    public record Amount(String amount, String currency) {
    }

    public record Reminder(LocalDate targetDate, int leadDays, Instant dueAt, String state) {
    }
}
