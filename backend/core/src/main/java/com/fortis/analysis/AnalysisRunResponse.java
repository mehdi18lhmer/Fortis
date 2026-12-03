package com.fortis.analysis;

import java.time.LocalDate;
import java.util.List;

import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * STEP A — What Python answers from POST /v1/analysis/run. Deterministic results (no LLM):
 * the Financial Analyzer (monthly/annual equivalents) and the Monitoring Engine (which reminders
 * are due TODAY, and which queued ones are no longer right).
 *
 * Money stays a STRING ("36.6666…" plus a "36.67" display twin): Java never parses a price into
 * a double, and null always means unknown (§19.6, §19.8).
 *
 * @param status COMPLETED, PARTIAL or FAILED (same names as analysis_runs.run_status)
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record AnalysisRunResponse(
        String schemaVersion,
        String requestId,
        String status,
        String orchestratorVersion,
        LocalDate asOf,
        String timeZone,
        Financial financial,
        Monitoring monitoring,
        List<String> notes) {

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record ComponentError(String code, String itemId) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Financial(
            String status,
            String componentVersion,
            List<ComponentError> errors,
            List<FinancialItem> items,
            List<CurrencyTotal> totals,
            int excludedUnknown,
            boolean totalsComplete) {
    }

    /** @param status COMPUTED, UNKNOWN_AMOUNT, UNKNOWN_BILLING_CYCLE or INVALID */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record FinancialItem(
            String subscriptionId,
            String status,
            String originalAmount,
            String currency,
            String billingCycle,
            String monthlyEquivalent,
            String monthlyEquivalentDisplay,
            String annualEquivalent,
            String annualEquivalentDisplay,
            String assumption,
            String errorCode) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record CurrencyTotal(
            String currency,
            String monthlyTotal,
            String monthlyTotalDisplay,
            String annualTotal,
            String annualTotalDisplay,
            int subscriptionCount) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Monitoring(
            String status,
            String componentVersion,
            List<ComponentError> errors,
            List<Candidate> candidates,
            List<Status> statuses,
            List<Superseded> superseded) {
    }

    /**
     * A reminder that is due NOW (at most one per subscription).
     *
     * @param kind     RENEWAL_UPCOMING or TRIAL_ENDING
     * @param notifyOn the day to deliver it (the analysis date, in the user's time zone)
     */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Candidate(
            String subscriptionId,
            String kind,
            LocalDate targetDate,
            int leadDays,
            LocalDate fireOn,
            LocalDate notifyOn,
            int daysUntil,
            boolean isCatchUp,
            String dateBasis,
            List<String> flags,
            String dedupKey) {
    }

    /** What the engine decided for one subscription (CANDIDATE_DUE, SCHEDULED_LATER, NO_DATE, …). */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Status(
            String subscriptionId,
            String kind,
            String outcome,
            LocalDate targetDate,
            String dateBasis,
            List<String> flags,
            LocalDate nextCheckOn) {
    }

    /** A reminder already queued that must NOT be sent any more (e.g. the renewal date changed). */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Superseded(
            String subscriptionId,
            String kind,
            LocalDate targetDate,
            int leadDays,
            String deliveryStatus,
            String reason) {
    }
}
