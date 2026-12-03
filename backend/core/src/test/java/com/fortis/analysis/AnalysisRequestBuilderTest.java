package com.fortis.analysis;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.fortis.reminders.ReminderSettings;
import com.fortis.subscriptions.SubscriptionRepository.ForAnalysis;

import tools.jackson.databind.json.JsonMapper;

/**
 * STEP A — Unit tests for AnalysisRequestBuilder, including your TODO schedule().
 * Run only this class: ./mvnw test -Dtest=AnalysisRequestBuilderTest
 */
class AnalysisRequestBuilderTest {

    private static final UUID SUB = UUID.fromString("30000000-0000-4000-8000-0000000000c1");
    private static final UUID EVIDENCE = UUID.fromString("40000000-0000-4000-8000-0000000000e1");
    private static final LocalDate RENEWAL = LocalDate.parse("2026-12-21");

    private static ForAnalysis sub(LocalDate renewal, String basis, List<UUID> evidence) {
        return new ForAnalysis(SUB, new BigDecimal("110.0000"), "MAD", "MONTHLY", "LIKELY", renewal, basis, evidence);
    }

    // ---- schedule(): your TODO ------------------------------------------------------------

    @Test
    void aDateReadFromTheReceiptIsSentWithItsEvidence() {
        var schedule = AnalysisRequestBuilder.schedule(sub(RENEWAL, "STATED_ON_EVIDENCE", List.of(EVIDENCE)));

        assertThat(schedule.subscriptionId()).isEqualTo(SUB.toString());
        assertThat(schedule.state()).isEqualTo("LIKELY");
        assertThat(schedule.nextRenewalOn()).isEqualTo(RENEWAL);
        assertThat(schedule.renewalDateBasis()).isEqualTo("STATED_ON_EVIDENCE");
        assertThat(schedule.evidenceRefs()).containsExactly(EVIDENCE.toString());
    }

    @Test
    void aDateTheUserGaveIsSentAsUserProvided() {
        var schedule = AnalysisRequestBuilder.schedule(sub(RENEWAL, "USER_PROVIDED", List.of()));

        assertThat(schedule.nextRenewalOn()).isEqualTo(RENEWAL);
        assertThat(schedule.renewalDateBasis()).isEqualTo("USER_PROVIDED");
    }

    @Test
    void noDateMeansUnknown() {
        var schedule = AnalysisRequestBuilder.schedule(sub(null, null, List.of(EVIDENCE)));

        assertThat(schedule.nextRenewalOn()).isNull();
        assertThat(schedule.renewalDateBasis()).isEqualTo("UNKNOWN");
        assertThat(schedule.evidenceRefs()).containsExactly(EVIDENCE.toString()); // still sent
    }

    @Test
    void aDateWithoutARecordedBasisIsNotTrusted() {
        // Rows written before V9 have a date but no basis: we cannot say where it came from.
        var schedule = AnalysisRequestBuilder.schedule(sub(RENEWAL, null, List.of(EVIDENCE)));

        assertThat(schedule.nextRenewalOn()).isNull();
        assertThat(schedule.renewalDateBasis()).isEqualTo("UNKNOWN");
    }

    @Test
    void stated_on_evidenceWithoutAnyEvidenceIsNotTrusted() {
        var schedule = AnalysisRequestBuilder.schedule(sub(RENEWAL, "STATED_ON_EVIDENCE", List.of()));

        assertThat(schedule.nextRenewalOn()).isNull();
        assertThat(schedule.renewalDateBasis()).isEqualTo("UNKNOWN");
        assertThat(schedule.evidenceRefs()).isEmpty();
    }

    // ---- already done -----------------------------------------------------------------------

    @Test
    void billingCyclesThePythonAnalyzerCannotComputeBecomeUnknown() {
        assertThat(AnalysisRequestBuilder.pythonBillingCycle("MONTHLY")).isEqualTo("MONTHLY");
        assertThat(AnalysisRequestBuilder.pythonBillingCycle("ANNUAL")).isEqualTo("YEARLY");
        assertThat(AnalysisRequestBuilder.pythonBillingCycle("SEMIANNUAL")).isEqualTo("UNKNOWN");
        assertThat(AnalysisRequestBuilder.pythonBillingCycle("IRREGULAR")).isEqualTo("UNKNOWN");
        assertThat(AnalysisRequestBuilder.pythonBillingCycle(null)).isEqualTo("UNKNOWN");
    }

    @Test
    void anUnknownAmountIsSentAsNullNeverZero() {
        var unknown = new ForAnalysis(SUB, null, null, null, "LIKELY", null, null, List.of());
        var price = AnalysisRequestBuilder.price(unknown);
        assertThat(price.amount()).isNull();
        assertThat(price.billingCycle()).isEqualTo("UNKNOWN");
        assertThat(AnalysisRequestBuilder.price(sub(null, null, List.of())).amount()).isEqualTo("110.0000");
    }

    @Test
    void theRequestUsesPythonsSnakeCaseNamesAndIsoDates() {
        var builder = new AnalysisRequestBuilder(new ReminderSettings("defaults-v1", List.of(1, 7), List.of(3), 9));
        var request = builder.build(UUID.fromString("00000000-0000-4000-8000-0000000000aa"), "analysis:r1",
                LocalDate.parse("2026-12-18"), ZoneId.of("Africa/Casablanca"),
                List.of(sub(RENEWAL, "USER_PROVIDED", List.of())), List.of());

        String json = JsonMapper.builder().build().writeValueAsString(request);

        assertThat(json).contains("\"schema_version\":\"ai-api-v1\"", "\"request_id\":\"analysis:r1\"",
                "\"as_of\":\"2026-12-18\"", "\"time_zone\":\"Africa/Casablanca\"",
                "\"renewal_lead_days\":[7,1]", // longest first, as the engine wants
                "\"allow_estimated_dates\":false", "\"next_renewal_on\":\"2026-12-21\"");
        assertThat(json).doesNotContain("requestId", "MAD per month");
    }
}
