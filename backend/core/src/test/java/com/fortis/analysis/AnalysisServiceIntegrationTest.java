package com.fortis.analysis;

import static com.fortis.analysis.AnalysisFixtures.RENEWAL;
import static com.fortis.analysis.AnalysisFixtures.candidate;
import static com.fortis.analysis.AnalysisFixtures.response;
import static com.fortis.analysis.AnalysisFixtures.subscription;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import com.fortis.common.ai.AiServiceException;
import com.fortis.common.outbox.OutboxEvent;
import com.fortis.common.outbox.Outbox;
import com.fortis.support.IntegrationTest;
import com.fortis.support.TestUsers;

/**
 * STEP A — The whole analysis flow on real PostgreSQL, with the Python service replaced by a
 * Mockito mock (its real JSON is covered by HttpAnalysisClientTest and the Python tests).
 */
@IntegrationTest
class AnalysisServiceIntegrationTest {

    private static final ZoneId ZONE = ZoneId.of("Africa/Casablanca");
    private static final LocalDate AS_OF = LocalDate.parse("2026-12-18");

    @MockitoBean
    private AnalysisClient client;

    @MockitoBean
    private ValueClient valueClient;

    @Autowired
    private AnalysisService analysis;

    @Autowired
    private AnalysisWorker worker;

    @Autowired
    private DailyAnalysisScheduler daily;

    @Autowired
    private Outbox outbox;

    @Autowired
    private JdbcClient jdbc;

    private UUID user;

    @BeforeEach
    void setUp() {
        jdbc.sql("UPDATE outbox_events SET processed_at = now() WHERE processed_at IS NULL").update();
        user = TestUsers.create(jdbc);
        valuePolicyAnswers("INSUFFICIENT_EVIDENCE");
    }

    private void valuePolicyAnswers(String level) {
        doAnswer(call -> AnalysisFixtures.valueResponse(call.getArgument(0), level)).when(valueClient).assess(any());
    }

    /**
     * doAnswer(...).when(client).run(...) instead of when(client.run(...)).thenAnswer(...): the
     * second form CALLS client.run() while setting up, which would trigger the previous stub.
     */
    private void engineAnswers(boolean withCandidate) {
        doAnswer(call -> {
            AnalysisRunRequest request = call.getArgument(0);
            var candidates = withCandidate
                    ? request.monitoring().schedules().stream()
                            .filter(s -> s.nextRenewalOn() != null)
                            .map(s -> candidate(UUID.fromString(s.subscriptionId()), s.nextRenewalOn(), 3, request.asOf()))
                            .toList()
                    : List.<AnalysisRunResponse.Candidate>of();
            return response(request, candidates, List.of());
        }).when(client).run(any());
    }

    private int count(String sql) {
        return jdbc.sql(sql).param("u", user).query(Integer.class).single();
    }

    @Test
    void storesTheRunResultsAndOneReminderWithItsOutboxEvent() {
        UUID sub = subscription(jdbc, user, RENEWAL, "STATED_ON_EVIDENCE");
        engineAnswers(true);

        var outcome = analysis.run(user, "analysis:test-1", AS_OF, ZONE);

        assertThat(outcome.status()).isEqualTo("COMPLETED");
        assertThat(outcome.remindersQueued()).isEqualTo(1);
        var run = jdbc.sql("SELECT run_status, time_zone, component_versions->>'monitoring' AS mv FROM analysis_runs WHERE user_id = :u")
                .param("u", user).query().singleRow();
        assertThat(run).containsEntry("run_status", "COMPLETED").containsEntry("time_zone", "Africa/Casablanca")
                .containsEntry("mv", "monitoring-v1");
        assertThat(jdbc.sql("""
                        SELECT component || ':' || completeness || ':' || coalesce(structured_result_json->>'monthly_equivalent_display', '-')
                          FROM analysis_results WHERE user_id = :u AND subscription_id = :s ORDER BY component""")
                .param("u", user).param("s", sub).query(String.class).list())
                .containsExactly("FINANCIAL:COMPLETE:110.00", "MONITORING:COMPLETE:-");
        assertThat(count("SELECT count(*) FROM reminders WHERE user_id = :u AND state = 'QUEUED' AND outbox_event_id IS NOT NULL")).isEqualTo(1);
    }

    @Test
    void whatWeSendIsMinimalAndScopedToTheUser() {
        subscription(jdbc, user, RENEWAL, "STATED_ON_EVIDENCE");
        subscription(jdbc, TestUsers.create(jdbc), RENEWAL, "STATED_ON_EVIDENCE"); // someone else's
        engineAnswers(false);

        analysis.run(user, "analysis:test-2", AS_OF, ZONE);

        ArgumentCaptor<AnalysisRunRequest> sent = ArgumentCaptor.forClass(AnalysisRunRequest.class);
        verify(client).run(sent.capture());
        AnalysisRunRequest request = sent.getValue();
        assertThat(request.userRef()).isEqualTo(user.toString());
        assertThat(request.prices()).hasSize(1); // only this user's subscription
        assertThat(request.monitoring().schedules().getFirst().evidenceRefs()).hasSize(1);
        assertThat(request.toString()).doesNotContain("Synthetic Merchant"); // no merchant names
    }

    @Test
    void theSameRequestIsNeverStoredTwice() {
        subscription(jdbc, user, RENEWAL, "STATED_ON_EVIDENCE");
        engineAnswers(true);

        analysis.run(user, "analysis:test-3", AS_OF, ZONE);
        var again = analysis.run(user, "analysis:test-3", AS_OF, ZONE);

        assertThat(again.status()).isEqualTo("ALREADY_DONE");
        verify(client, times(1)).run(any());
        assertThat(count("SELECT count(*) FROM analysis_runs WHERE user_id = :u")).isEqualTo(1);
    }

    @Test
    void theNextRunSendsTheQueuedReminderAsHistory() {
        UUID sub = subscription(jdbc, user, RENEWAL, "STATED_ON_EVIDENCE");
        engineAnswers(true);
        analysis.run(user, "analysis:test-4a", AS_OF, ZONE);

        analysis.run(user, "analysis:test-4b", AS_OF.plusDays(1), ZONE);

        ArgumentCaptor<AnalysisRunRequest> sent = ArgumentCaptor.forClass(AnalysisRunRequest.class);
        verify(client, times(2)).run(sent.capture());
        assertThat(sent.getAllValues().get(1).monitoring().history()).singleElement().satisfies(h -> {
            assertThat(h.subscriptionId()).isEqualTo(sub.toString());
            assertThat(h.kind()).isEqualTo("RENEWAL_UPCOMING");
            assertThat(h.deliveryStatus()).isEqualTo("QUEUED");
        });
    }

    @Test
    void supersededRemindersAreCancelled() {
        UUID sub = subscription(jdbc, user, RENEWAL, "STATED_ON_EVIDENCE");
        engineAnswers(true);
        analysis.run(user, "analysis:test-5a", AS_OF, ZONE);
        doAnswer(call -> response(call.getArgument(0), List.of(), List.of(
                new AnalysisRunResponse.Superseded(sub.toString(), "RENEWAL_UPCOMING", RENEWAL, 3, "QUEUED", "TARGET_DATE_CHANGED"))))
                .when(client).run(any());

        var outcome = analysis.run(user, "analysis:test-5b", AS_OF, ZONE);

        assertThat(outcome.remindersCancelled()).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM reminders WHERE user_id = :u AND state = 'CANCELLED'")).isEqualTo(1);
    }

    @Test
    void anAnswerAboutASubscriptionWeDidNotSendIsIgnored() {
        subscription(jdbc, user, RENEWAL, "STATED_ON_EVIDENCE");
        UUID foreign = subscription(jdbc, TestUsers.create(jdbc), RENEWAL, "STATED_ON_EVIDENCE");
        doAnswer(call -> response(call.getArgument(0), List.of(candidate(foreign, RENEWAL, 3, AS_OF)), List.of()))
                .when(client).run(any());

        var outcome = analysis.run(user, "analysis:test-6", AS_OF, ZONE);

        assertThat(outcome.remindersQueued()).isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM reminders WHERE subscription_id = :s").param("s", foreign)
                .query(Integer.class).single()).isZero();
    }

    @Test
    void whenPythonIsDownNothingIsWritten() {
        subscription(jdbc, user, RENEWAL, "STATED_ON_EVIDENCE");
        doThrow(new AiServiceException("AI_UNREACHABLE")).when(client).run(any());

        assertThatThrownBy(() -> analysis.run(user, "analysis:test-7", AS_OF, ZONE)).isInstanceOf(AiServiceException.class);
        assertThat(count("SELECT count(*) FROM analysis_runs WHERE user_id = :u")).isZero();
    }

    @Test
    void aUserWithoutSubscriptionsIsNotSentToPython() {
        assertThat(analysis.run(user, "analysis:test-8", AS_OF, ZONE).status()).isEqualTo("NOTHING_TO_ANALYZE");
        verify(client, never()).run(any());
    }

    @Test
    void theWorkerProcessesAnalysisRequestedEventsAndRetriesFailures() {
        subscription(jdbc, user, RENEWAL, "STATED_ON_EVIDENCE");
        outbox.add(new OutboxEvent.New("analysis:test:" + user, OutboxEvent.EventTypes.ANALYSIS_REQUESTED, user,
                Map.of("userId", user.toString()), user));
        doThrow(new AiServiceException("AI_HTTP_503")).when(client).run(any());

        assertThat(worker.processDue()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT error_status FROM outbox_events WHERE idempotency_key = :k")
                .param("k", "analysis:test:" + user).query(String.class).single()).isEqualTo("AI_HTTP_503");

        // make it due again, and let Python answer this time
        jdbc.sql("UPDATE outbox_events SET available_at = now() - interval '1 hour' WHERE idempotency_key = :k").param("k", "analysis:test:" + user).update();
        engineAnswers(true);
        assertThat(worker.processDue()).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM analysis_runs WHERE user_id = :u")).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM reminders WHERE user_id = :u")).isEqualTo(1);
    }

    @Test
    void theDailyJobAsksOncePerUserPerDayAndOnlyForUpcomingRenewals() {
        subscription(jdbc, user, LocalDate.now().plusDays(10), "STATED_ON_EVIDENCE");
        UUID pastOnly = TestUsers.create(jdbc);
        subscription(jdbc, pastOnly, LocalDate.now().minusDays(30), "STATED_ON_EVIDENCE");

        daily.enqueueForToday();
        daily.enqueueForToday(); // a second run the same day adds nothing

        assertThat(jdbc.sql("SELECT count(*) FROM outbox_events WHERE event_type = 'ANALYSIS_REQUESTED' AND aggregate_id = :u")
                .param("u", user).query(Integer.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT count(*) FROM outbox_events WHERE event_type = 'ANALYSIS_REQUESTED' AND aggregate_id = :u")
                .param("u", pastOnly).query(Integer.class).single()).isZero();
    }

    // ---- STEP B: value assessment + template recommendation ---------------------------------

    @Test
    void eachSubscriptionGetsAnAssessmentAndADraftTemplateRecommendation() {
        UUID sub = subscription(jdbc, user, RENEWAL, "STATED_ON_EVIDENCE");
        engineAnswers(false);

        var outcome = analysis.run(user, "analysis:value-1", AS_OF, ZONE);

        assertThat(outcome.assessments()).isEqualTo(1);
        var assessment = jdbc.sql("""
                        SELECT id, level, evidence_quality, usage_missing, policy_version, reasons_json::text AS reasons,
                               analysis_run_id IS NOT NULL AS has_run
                          FROM value_assessments WHERE user_id = :u AND subscription_id = :s""")
                .param("u", user).param("s", sub).query().singleRow();
        assertThat(assessment).containsEntry("level", "INSUFFICIENT_EVIDENCE").containsEntry("usage_missing", true)
                .containsEntry("policy_version", "value-v1-draft").containsEntry("has_run", true);
        var recommendation = jdbc.sql("""
                        SELECT action, status, explanation, model_version, requires_user_approval, assessment_id,
                               jsonb_array_length(evidence_refs) AS evidence
                          FROM recommendations WHERE user_id = :u AND subscription_id = :s""")
                .param("u", user).param("s", sub).query().singleRow();
        assertThat(recommendation).containsEntry("action", "KEEP")
                .containsEntry("status", "DRAFT") // the policy is a DRAFT: not shown to users
                .containsEntry("requires_user_approval", true)
                .containsEntry("assessment_id", assessment.get("id"))
                .containsEntry("evidence", 1);
        assertThat(recommendation.get("model_version")).isNull(); // no LLM wrote it
        assertThat((String) recommendation.get("explanation")).contains("Answer a few short questions");
        // The Recommendation Agent is OFF by default: not asked, so no audit row either (ADR 0012).
        assertThat(count("SELECT count(*) FROM agent_runs WHERE user_id = :u AND agent_role = 'RECOMMENDATION'"))
                .isZero();
    }

    @Test
    void theLatestAnswersAreSentButNeverTheNotes() {
        UUID sub = subscription(jdbc, user, RENEWAL, "STATED_ON_EVIDENCE");
        UUID answers = jdbc.sql("""
                        INSERT INTO questionnaire_responses (user_id, subscription_id, importance, satisfaction,
                                                             affordability, replaceability, notes, questionnaire_version)
                        VALUES (:u, :s, 5, 4, 'MANAGEABLE', 'HARD', 'private synthetic note', 'questionnaire-v1')
                        RETURNING id""")
                .param("u", user).param("s", sub).query(UUID.class).single();
        engineAnswers(false);
        valuePolicyAnswers("HIGH");

        analysis.run(user, "analysis:value-2", AS_OF, ZONE);

        ArgumentCaptor<ValueAssessRequest> sent = ArgumentCaptor.forClass(ValueAssessRequest.class);
        verify(valueClient).assess(sent.capture());
        var item = sent.getValue().items().getFirst();
        assertThat(item.questionnaire().importance()).isEqualTo(5);
        assertThat(item.questionnaire().responseId()).isEqualTo(answers.toString());
        assertThat(sent.getValue().toString()).doesNotContain("private synthetic note");
        assertThat(jdbc.sql("SELECT questionnaire_response_id FROM value_assessments WHERE user_id = :u")
                .param("u", user).query(UUID.class).single()).isEqualTo(answers);
    }

    @Test
    void aNewAssessmentExpiresTheOlderOpenRecommendation() {
        subscription(jdbc, user, RENEWAL, "STATED_ON_EVIDENCE");
        engineAnswers(false);
        analysis.run(user, "analysis:value-3a", AS_OF, ZONE);
        valuePolicyAnswers("HIGH");

        analysis.run(user, "analysis:value-3b", AS_OF, ZONE);

        assertThat(jdbc.sql("SELECT action || ':' || status FROM recommendations WHERE user_id = :u ORDER BY created_at, status")
                .param("u", user).query(String.class).list()).containsExactlyInAnyOrder("KEEP:EXPIRED", "KEEP:DRAFT");
        assertThat(count("SELECT count(*) FROM value_assessments WHERE user_id = :u")).isEqualTo(2);
    }

    @Test
    void ifTheValuePolicyIsDownNothingOfTheRunIsWritten() {
        subscription(jdbc, user, RENEWAL, "STATED_ON_EVIDENCE");
        engineAnswers(true);
        doThrow(new AiServiceException("AI_HTTP_503")).when(valueClient).assess(any());

        assertThatThrownBy(() -> analysis.run(user, "analysis:value-4", AS_OF, ZONE)).isInstanceOf(AiServiceException.class);
        assertThat(count("SELECT count(*) FROM analysis_runs WHERE user_id = :u")).isZero();
        assertThat(count("SELECT count(*) FROM reminders WHERE user_id = :u")).isZero(); // retried later as a whole
    }
}
