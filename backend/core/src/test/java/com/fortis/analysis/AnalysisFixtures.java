package com.fortis.analysis;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Helpers for the analysis/reminder integration tests: SYNTHETIC subscriptions written directly
 * with SQL (so these tests do not depend on the discovery/confirm flow), and fake engine answers.
 */
final class AnalysisFixtures {

    static final LocalDate RENEWAL = LocalDate.parse("2026-12-21");

    private AnalysisFixtures() {
    }

    /** A LIKELY Canva-like subscription with a stated renewal date and one linked evidence row. */
    static UUID subscription(JdbcClient jdbc, UUID userId, LocalDate renewal, String basis) {
        UUID merchant = jdbc.sql("""
                        INSERT INTO merchants (normalized_name) VALUES (:n)
                        ON CONFLICT (normalized_name) DO UPDATE SET normalized_name = EXCLUDED.normalized_name
                        RETURNING id""")
                .param("n", "Synthetic Merchant " + UUID.randomUUID()).query(UUID.class).single();
        UUID sub = jdbc.sql("""
                        INSERT INTO subscriptions (user_id, merchant_id, plan, amount, currency, billing_cycle,
                                                   next_renewal, next_renewal_basis, state)
                        VALUES (:u, :m, 'Synthetic Pro', 110.00, 'MAD', 'MONTHLY', :r, :b, 'LIKELY')
                        RETURNING id""")
                .param("u", userId).param("m", merchant).param("r", renewal).param("b", basis)
                .query(UUID.class).single();
        jdbc.sql("""
                        INSERT INTO evidence (user_id, subscription_id, source_type, event_type, status, captured_at, evidence_ref)
                        VALUES (:u, :s, 'PASTED_TEXT', 'SUBSCRIPTION_CLAIM', 'EXTRACTED', now(), 'synthetic')""")
                .param("u", userId).param("s", sub).update();
        return sub;
    }

    static AnalysisRunResponse.Candidate candidate(UUID subscriptionId, LocalDate target, int leadDays, LocalDate notifyOn) {
        return new AnalysisRunResponse.Candidate(subscriptionId.toString(), "RENEWAL_UPCOMING", target, leadDays,
                target.minusDays(leadDays), notifyOn, (int) (target.toEpochDay() - notifyOn.toEpochDay()), false,
                "STATED_ON_EVIDENCE", List.of(), "monitoring-v1|key");
    }

    /** A Python answer echoing the request id, with the given reminders decisions. */
    static AnalysisRunResponse response(AnalysisRunRequest request, List<AnalysisRunResponse.Candidate> candidates,
            List<AnalysisRunResponse.Superseded> superseded) {
        var items = request.prices().stream().map(p -> new AnalysisRunResponse.FinancialItem(
                p.subscriptionId(), "COMPUTED", "110.0000", "MAD", "MONTHLY", "110.0000", "110.00", "1320.0000",
                "1320.00", "Billed monthly", null)).toList();
        var statuses = request.monitoring().schedules().stream().map(s -> new AnalysisRunResponse.Status(
                s.subscriptionId(), "RENEWAL_UPCOMING", s.nextRenewalOn() == null ? "NO_DATE" : "SCHEDULED_LATER",
                s.nextRenewalOn(), s.renewalDateBasis(), List.of(), null)).toList();
        return new AnalysisRunResponse(AnalysisRunRequest.SCHEMA_VERSION, request.requestId(), "COMPLETED",
                "orchestrator-v1", request.asOf(), request.timeZone(),
                new AnalysisRunResponse.Financial("SUCCEEDED", "financial-v1", List.of(), items, List.of(), 0, true),
                new AnalysisRunResponse.Monitoring("SUCCEEDED", "monitoring-v1", List.of(), candidates, statuses, superseded),
                List.of());
    }

    /** A value-policy answer echoing the request: the same level for every item, as the DRAFT policy. */
    static ValueAssessResponse valueResponse(ValueAssessRequest request, String level) {
        var assessments = request.items().stream().map(item -> new ValueAssessResponse.Assessment(
                item.subscriptionId(), level,
                "INSUFFICIENT_EVIDENCE".equals(level) ? "INSUFFICIENT" : "PARTIAL", true,
                !"INSUFFICIENT_EVIDENCE".equals(level), "value-v1-draft", "DRAFT",
                item.questionnaire() == null ? List.of("POLICY_DRAFT", "QUESTIONNAIRE_MISSING", "USAGE_MISSING")
                        : List.of("POLICY_DRAFT", "USAGE_MISSING", "STRONG_DECLARED_VALUE"),
                new ValueAssessResponse.Financial("COMPUTED", "MAD", "MONTHLY", "110.00"))).toList();
        return new ValueAssessResponse(AnalysisRunRequest.SCHEMA_VERSION, request.requestId(), "value-v1-draft",
                "DRAFT", assessments);
    }
}
