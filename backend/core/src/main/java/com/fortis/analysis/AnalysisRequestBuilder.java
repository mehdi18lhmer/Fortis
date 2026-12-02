package com.fortis.analysis;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;

import org.springframework.stereotype.Component;

import com.fortis.reminders.ReminderSettings;
import com.fortis.subscriptions.SubscriptionFields;
import com.fortis.subscriptions.SubscriptionRepository.ForAnalysis;

/**
 * STEP A — Turns the user's stored subscriptions into the analysis request (ARCHITECTURE.md §7:
 * "the backend validates, canonicalizes, and sends typed snapshots to the Python service").
 *
 * Two translations happen here, and both are about HONESTY:
 *   1. Billing cycles: the database knows more cycles than the Financial Analyzer. A cycle it
 *      cannot compute (SEMIANNUAL, BIENNIAL, IRREGULAR) is sent as UNKNOWN, so no monthly cost is
 *      invented. (ANNUAL is simply called YEARLY in Python.)
 *   2. Renewal dates: a date is only sent with the basis that PROVES where it came from. A date we
 *      cannot back up is sent as unknown, so the Monitoring Engine plans no reminder for it.
 *
 * Pure functions, no database: unit-tested in AnalysisRequestBuilderTest.
 */
@Component
public class AnalysisRequestBuilder {

    public static final String UNKNOWN = "UNKNOWN";

    private final ReminderSettings settings;

    public AnalysisRequestBuilder(ReminderSettings settings) {
        this.settings = settings;
    }

    /** The whole request for one user. */
    public AnalysisRunRequest build(UUID userId, String requestId, LocalDate asOf, ZoneId zone,
            List<ForAnalysis> subscriptions, List<AnalysisRunRequest.History> history) {
        return new AnalysisRunRequest(
                AnalysisRunRequest.SCHEMA_VERSION,
                requestId,
                userId.toString(),
                asOf,
                zone.getId(),
                subscriptions.stream().map(AnalysisRequestBuilder::price).toList(),
                new AnalysisRunRequest.Monitoring(
                        new AnalysisRunRequest.Preferences(settings.preferenceVersion(), zone.getId(),
                                settings.renewalLeadDays(), settings.trialLeadDays(), false),
                        subscriptions.stream().map(AnalysisRequestBuilder::schedule).toList(),
                        history));
    }

    /** One subscription's price for the Financial Analyzer (already done). */
    static AnalysisRunRequest.Price price(ForAnalysis s) {
        return new AnalysisRunRequest.Price(
                s.id().toString(),
                s.amount() == null ? null : s.amount().toPlainString(), // "110.0000", never 1.1E+2
                s.currency(),
                pythonBillingCycle(s.billingCycle()));
    }

    /** Database billing cycle -> Financial Analyzer billing cycle (already done). */
    static String pythonBillingCycle(String dbCycle) {
        if (dbCycle == null) {
            return UNKNOWN;
        }
        return switch (dbCycle) {
            case "WEEKLY", "MONTHLY", "QUARTERLY" -> dbCycle;
            case "ANNUAL" -> "YEARLY";
            // SEMIANNUAL, BIENNIAL, IRREGULAR, UNKNOWN: the analyzer has no rule -> no invented cost.
            default -> UNKNOWN;
        };
    }

    /**
     * TODO (you) — STEP A1: one subscription's renewal facts for the Monitoring Engine.
     *
     * The engine trusts what we send, so this is where we must be careful. Rules:
     *
     *   1. Start from s.nextRenewal() and s.nextRenewalBasis() (V9 column).
     *   2. If the date is null, OR the basis is null (not recorded: rows from before V9), the date
     *      is UNKNOWN: send nextRenewalOn = null and renewalDateBasis = UNKNOWN.
     *   3. If the basis is SubscriptionFields.STATED_ON_EVIDENCE but s.evidenceIds() is empty, we
     *      cannot prove it — treat it as UNKNOWN too (the engine would refuse it anyway).
     *   4. evidenceRefs = the evidence ids as strings (s.evidenceIds() mapped with UUID::toString).
     *      Send them in every case; they are ids only, never text.
     *   5. return new AnalysisRunRequest.Schedule(s.id().toString(), s.state(), date, basis, evidenceRefs);
     *
     * Remember: date null <=> basis "UNKNOWN". The engine refuses anything else.
     *
     * Test it with: ./mvnw test -Dtest=AnalysisRequestBuilderTest
     */
    static AnalysisRunRequest.Schedule schedule(ForAnalysis s) {
        throw new UnsupportedOperationException("TODO step A1: implement AnalysisRequestBuilder.schedule");
    }
}
