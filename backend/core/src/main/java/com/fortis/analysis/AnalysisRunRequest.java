package com.fortis.analysis;

import java.time.LocalDate;
import java.util.List;

import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * STEP A — What Spring Boot sends to the private Python endpoint POST /v1/analysis/run
 * (ARCHITECTURE.md §11.2). The Python side is ai/service/fortis_ai/api/analysis_wire.py.
 *
 * @JsonNaming(SnakeCaseStrategy): Java field requestId becomes JSON "request_id", the naming the
 * Python API uses. One annotation per record instead of @JsonProperty on every field.
 *
 * Minimal data (§7): ids, amounts, dates and states only. No merchant names, no email, no receipt
 * text. userRef is the user's internal UUID, used only to scope the reminder dedup keys.
 *
 * @param prices     one entry per subscription; amount null = unknown (never 0)
 * @param monitoring renewal schedules + reminder settings + reminders already queued/sent
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record AnalysisRunRequest(
        String schemaVersion,
        String requestId,
        String userRef,
        LocalDate asOf,
        String timeZone,
        List<Price> prices,
        Monitoring monitoring) {

    public static final String SCHEMA_VERSION = "ai-api-v1";

    /**
     * @param amount       decimal string like "110.0000", or null when unknown
     * @param billingCycle Python's names: WEEKLY, MONTHLY, QUARTERLY, YEARLY or UNKNOWN
     */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Price(String subscriptionId, String amount, String currency, String billingCycle) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Monitoring(Preferences preferences, List<Schedule> schedules, List<History> history) {
    }

    /** The reminder settings. Lead days = how many days before the date to remind (longest first). */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Preferences(
            String preferenceVersion,
            String timeZone,
            List<Integer> renewalLeadDays,
            List<Integer> trialLeadDays,
            boolean allowEstimatedDates) {
    }

    /**
     * One subscription's renewal facts.
     *
     * @param nextRenewalOn    null when unknown — then renewalDateBasis MUST be "UNKNOWN"
     * @param renewalDateBasis STATED_ON_EVIDENCE, USER_PROVIDED, ESTIMATED or UNKNOWN
     * @param evidenceRefs     evidence ids; STATED_ON_EVIDENCE requires at least one
     */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Schedule(
            String subscriptionId,
            String state,
            LocalDate nextRenewalOn,
            String renewalDateBasis,
            List<String> evidenceRefs) {
    }

    /** A reminder that already exists, so the engine never plans it twice. */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record History(
            String subscriptionId,
            String kind,
            LocalDate targetDate,
            int leadDays,
            String deliveryStatus) {
    }
}
