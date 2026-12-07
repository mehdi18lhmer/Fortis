package com.fortis.orchestration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import com.fortis.analysis.AnalysisClient;
import com.fortis.analysis.AnalysisWorker;
import com.fortis.analysis.ValueClient;
import com.fortis.common.ai.AiServiceException;
import com.fortis.common.outbox.OutboxEvent;
import com.fortis.discovery.DiscoveryClient;
import com.fortis.discovery.DiscoveryUnavailableException;
import com.fortis.discovery.DiscoveryWorker;
import com.fortis.discovery.ExtractionRequest;
import com.fortis.discovery.ExtractionResponse;
import com.fortis.ingestion.ReceiptRequest;
import com.fortis.ingestion.ReceiptService;
import com.fortis.support.IntegrationTest;
import com.fortis.support.TestUsers;

/**
 * The orchestrator on real PostgreSQL, through the real producers and workers. The Python AI
 * service is replaced by Mockito mocks; all receipts are synthetic.
 */
@IntegrationTest
class OrchestratorIntegrationTest {

    private static final String RECEIPT = """
            Synthetic receipt — Canva
            Plan: Canva Pro (monthly)
            Total paid: 110.00 MAD
            Next renewal: 2026-12-21
            """;

    @MockitoBean
    private DiscoveryClient discovery;

    @MockitoBean
    private AnalysisClient analysisClient;

    @MockitoBean
    private ValueClient valueClient;

    @Autowired
    private ReceiptService receipts;

    @Autowired
    private DiscoveryWorker discoveryWorker;

    @Autowired
    private AnalysisWorker analysisWorker;

    @Autowired
    private Orchestrator orchestrator;

    @Autowired
    private WorkflowRetentionJob retention;

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JdbcClient jdbc;

    private UUID user;

    @BeforeEach
    void setUp() {
        jdbc.sql("UPDATE outbox_events SET processed_at = now() WHERE processed_at IS NULL").update();
        user = TestUsers.create(jdbc);
        TestUsers.grantReceiptConsent(jdbc, user);
    }

    @Test
    void aReceiptRunGoesThroughDiscoveryWaitsForTheUserThenQueuesTheAnalysis() throws Exception {
        UUID evidence = upload();
        assertThat(run(evidence)).containsEntry("status", "RUNNING").containsEntry("current_step", "DISCOVERY")
                .containsEntry("trigger", "UPLOAD").containsEntry("definition_version", "workflows-v1");
        assertThat(steps(evidence)).containsExactly("DISCOVERY:PENDING", "USER_REVIEW:PENDING", "ANALYSIS:PENDING");

        when(discovery.extract(any())).thenReturn(completed());
        discoveryWorker.processDue();
        assertThat(run(evidence)).containsEntry("status", "WAITING_FOR_USER").containsEntry("current_step", "USER_REVIEW");
        assertThat(steps(evidence)).containsExactly("DISCOVERY:SUCCEEDED", "USER_REVIEW:WAITING", "ANALYSIS:PENDING");
        assertThat(step(evidence, "DISCOVERY")).containsEntry("attempts", 1).containsEntry("outcome", "CANDIDATE_CREATED");

        UUID candidate = jdbc.sql("SELECT id FROM discovery_candidates WHERE evidence_id = :e").param("e", evidence)
                .query(UUID.class).single();
        mvc.perform(post("/v1/discoveries/" + candidate + "/confirm").with(TestUsers.as(user))).andExpect(status().isOk());
        assertThat(run(evidence)).containsEntry("status", "RUNNING").containsEntry("current_step", "ANALYSIS");
        assertThat(steps(evidence)).containsExactly("DISCOVERY:SUCCEEDED", "USER_REVIEW:SUCCEEDED", "ANALYSIS:PENDING");
        assertThat(step(evidence, "USER_REVIEW")).containsEntry("outcome", "CONFIRMED");
        // The same outbox job as before the orchestrator (same key), now owned by the ANALYSIS step.
        assertThat(step(evidence, "ANALYSIS")).containsEntry("job_key", "analysis:candidate-confirmed:" + candidate);

        // The analysis service is down: the step retries, the run is still running.
        when(analysisClient.run(any())).thenThrow(new AiServiceException("AI_UNREACHABLE"));
        analysisWorker.processDue();
        assertThat(step(evidence, "ANALYSIS")).containsEntry("status", "RETRYING").containsEntry("error_code", "AI_UNREACHABLE")
                .containsEntry("attempts", 1);
        assertThat(run(evidence)).containsEntry("status", "RUNNING");

        // The user sees the run through the API, newest first, with its steps.
        mvc.perform(get("/v1/workflows").with(TestUsers.as(user))).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].workflow").value("RECEIPT"))
                .andExpect(jsonPath("$[0].subjectId").value(evidence.toString()))
                .andExpect(jsonPath("$[0].steps.length()").value(3))
                .andExpect(jsonPath("$[0].steps[2].status").value("RETRYING"))
                .andExpect(jsonPath("$[0].steps[2].errorCode").value("AI_UNREACHABLE"));
        String id = String.valueOf(run(evidence).get("id"));
        mvc.perform(get("/v1/workflows/" + id).with(TestUsers.as(user))).andExpect(status().isOk())
                .andExpect(jsonPath("$.currentStep").value("ANALYSIS"));
        // Another user's run is a 404, like a run that does not exist.
        mvc.perform(get("/v1/workflows/" + id).with(TestUsers.as(TestUsers.create(jdbc)))).andExpect(status().isNotFound());
    }

    @Test
    void notASubscriptionEndsTheRunWithoutAskingTheUser() {
        UUID evidence = upload();
        when(discovery.extract(any())).thenReturn(new ExtractionResponse(ExtractionRequest.SCHEMA_VERSION, "req",
                ExtractionResponse.ABSTAINED, null, "NOT_A_SUBSCRIPTION_RECEIPT", agent()));
        discoveryWorker.processDue();

        assertThat(run(evidence)).containsEntry("status", "COMPLETED").containsEntry("outcome", "NOT_A_SUBSCRIPTION");
        assertThat(run(evidence).get("finished_at")).isNotNull();
        assertThat(steps(evidence)).containsExactly("DISCOVERY:SUCCEEDED", "USER_REVIEW:SKIPPED", "ANALYSIS:SKIPPED");
    }

    @Test
    void rejectingTheDiscoveryEndsTheRunAndQueuesNoAnalysis() throws Exception {
        UUID evidence = upload();
        when(discovery.extract(any())).thenReturn(completed());
        discoveryWorker.processDue();
        UUID candidate = jdbc.sql("SELECT id FROM discovery_candidates WHERE evidence_id = :e").param("e", evidence)
                .query(UUID.class).single();

        mvc.perform(post("/v1/discoveries/" + candidate + "/reject").with(TestUsers.as(user))).andExpect(status().is2xxSuccessful());

        assertThat(run(evidence)).containsEntry("status", "COMPLETED").containsEntry("outcome", "REJECTED");
        assertThat(steps(evidence)).containsExactly("DISCOVERY:SUCCEEDED", "USER_REVIEW:SUCCEEDED", "ANALYSIS:SKIPPED");
        assertThat(jdbc.sql("SELECT count(*) FROM outbox_events WHERE event_type = 'ANALYSIS_REQUESTED' AND aggregate_id = :u")
                .param("u", user).query(Integer.class).single()).isZero();
    }

    @Test
    void aJobThatKeepsFailingFailsItsStepAndTheRun() {
        UUID evidence = upload();
        when(discovery.extract(any())).thenThrow(new DiscoveryUnavailableException("AI_HTTP_503"));
        discoveryWorker.processDue();
        assertThat(step(evidence, "DISCOVERY")).containsEntry("status", "RETRYING").containsEntry("error_code", "AI_HTTP_503");

        // The outbox's last attempt: the worker gives up.
        jdbc.sql("""
                        UPDATE outbox_events SET retry_count = 5, available_at = now() - interval '1 hour'
                         WHERE idempotency_key = :k""").param("k", "evidence-received:" + evidence).update();
        discoveryWorker.processDue();

        assertThat(step(evidence, "DISCOVERY")).containsEntry("status", "FAILED").containsEntry("attempts", 2);
        assertThat(run(evidence)).containsEntry("status", "FAILED").containsEntry("outcome", "AI_HTTP_503");
        assertThat(steps(evidence)).containsExactly("DISCOVERY:FAILED", "USER_REVIEW:SKIPPED", "ANALYSIS:SKIPPED");
    }

    @Test
    void startingTheSameJobTwiceKeepsOneRunAndAnAnalysisRunCompletes() {
        OutboxEvent.New job = new OutboxEvent.New("analysis:test:" + UUID.randomUUID(), OutboxEvent.EventTypes.ANALYSIS_REQUESTED,
                user, Map.of("userId", user.toString(), "reason", "DAILY"));
        orchestrator.start(Workflow.ANALYSIS, user, user, "DAILY", job);
        orchestrator.start(Workflow.ANALYSIS, user, user, "DAILY", job);
        assertThat(jdbc.sql("SELECT count(*) FROM workflow_runs WHERE user_id = :u").param("u", user)
                .query(Integer.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT count(*) FROM outbox_events WHERE idempotency_key = :k").param("k", job.idempotencyKey())
                .query(Integer.class).single()).isEqualTo(1);

        analysisWorker.processDue(); // this user has no subscriptions: nothing to analyze, the run is done
        var run = jdbc.sql("SELECT status, outcome FROM workflow_runs WHERE user_id = :u").param("u", user).query().singleRow();
        assertThat(run).containsEntry("status", "COMPLETED").containsEntry("outcome", "NOTHING_TO_ANALYZE");
    }

    @Test
    void aStepCannotBeStartedByTheWrongJobAndNothingIsStored() {
        OutboxEvent.New wrong = new OutboxEvent.New("wrong:" + UUID.randomUUID(), OutboxEvent.EventTypes.EVIDENCE_RECEIVED,
                user, Map.of("userId", user.toString()));
        assertThatThrownBy(() -> orchestrator.start(Workflow.PRICE_CHECK, user, user, "USER", wrong))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> orchestrator.start(Workflow.ANALYSIS, user, user, "not a code",
                new OutboxEvent.New("x:" + UUID.randomUUID(), OutboxEvent.EventTypes.ANALYSIS_REQUESTED, user, Map.of())))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(jdbc.sql("SELECT count(*) FROM workflow_runs WHERE user_id = :u").param("u", user)
                .query(Integer.class).single()).isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM outbox_events WHERE idempotency_key = :k").param("k", wrong.idempotencyKey())
                .query(Integer.class).single()).isZero();
    }

    @Test
    void finishedRunsAreDeletedAfterTheRetentionButWaitingRunsAreKept() {
        UUID finished = upload();
        when(discovery.extract(any())).thenReturn(new ExtractionResponse(ExtractionRequest.SCHEMA_VERSION, "req",
                ExtractionResponse.ABSTAINED, null, "NOT_A_SUBSCRIPTION_RECEIPT", agent()));
        discoveryWorker.processDue();
        UUID waiting = upload();
        when(discovery.extract(any())).thenReturn(completed());
        discoveryWorker.processDue();
        jdbc.sql("""
                        UPDATE workflow_runs SET started_at = started_at - interval '40 days',
                               finished_at = finished_at - interval '40 days' WHERE user_id = :u""")
                .param("u", user).update();

        retention.deleteOld();

        assertThat(jdbc.sql("SELECT count(*) FROM workflow_runs WHERE subject_id = :s").param("s", finished)
                .query(Integer.class).single()).isZero();
        assertThat(run(waiting)).containsEntry("status", "WAITING_FOR_USER");
    }

    // ---- helpers ----

    private UUID upload() {
        return receipts.receive(user, new ReceiptRequest("key-" + UUID.randomUUID(), RECEIPT)).receipt().id();
    }

    private static ExtractionResponse.AgentInfo agent() {
        return new ExtractionResponse.AgentInfo("openai/gpt-oss-120b", "discovery-prompt-v1", "discovery-agent-test", 42);
    }

    private static ExtractionResponse completed() {
        Map<String, ExtractionResponse.ExtractedField> f = new LinkedHashMap<>();
        f.put("merchant", new ExtractionResponse.ExtractedField("Canva", "Synthetic receipt — Canva"));
        f.put("plan", new ExtractionResponse.ExtractedField("Canva Pro", "Plan: Canva Pro (monthly)"));
        f.put("amount", new ExtractionResponse.ExtractedField("110.00", "Total paid: 110.00 MAD"));
        f.put("currency", new ExtractionResponse.ExtractedField("MAD", "Total paid: 110.00 MAD"));
        f.put("billing_cycle", new ExtractionResponse.ExtractedField("MONTHLY", "Canva Pro (monthly)"));
        f.put("renewal_date", new ExtractionResponse.ExtractedField("2026-12-21", "Next renewal: 2026-12-21"));
        return new ExtractionResponse(ExtractionRequest.SCHEMA_VERSION, "req", ExtractionResponse.COMPLETED, f, null, agent());
    }

    private Map<String, Object> run(UUID subject) {
        return jdbc.sql("""
                        SELECT id, status, current_step, outcome, trigger, definition_version, finished_at
                          FROM workflow_runs WHERE workflow = 'RECEIPT' AND subject_id = :s""")
                .param("s", subject).query().singleRow();
    }

    private List<String> steps(UUID subject) {
        return jdbc.sql("""
                        SELECT s.step || ':' || s.status FROM workflow_steps s JOIN workflow_runs r ON r.id = s.run_id
                         WHERE r.subject_id = :s ORDER BY s.position""")
                .param("s", subject).query(String.class).list();
    }

    private Map<String, Object> step(UUID subject, String name) {
        return jdbc.sql("""
                        SELECT s.status, s.attempts, s.error_code, s.outcome, s.job_key
                          FROM workflow_steps s JOIN workflow_runs r ON r.id = s.run_id
                         WHERE r.subject_id = :s AND s.step = :n""")
                .param("s", subject).param("n", name).query().singleRow();
    }
}
