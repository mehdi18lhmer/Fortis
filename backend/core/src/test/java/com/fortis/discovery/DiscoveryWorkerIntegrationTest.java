package com.fortis.discovery;

import static com.fortis.discovery.DiscoveryFixtures.CANVA_RECEIPT;
import static com.fortis.discovery.DiscoveryFixtures.abstained;
import static com.fortis.discovery.DiscoveryFixtures.canvaFields;
import static com.fortis.discovery.DiscoveryFixtures.completed;
import static com.fortis.discovery.DiscoveryFixtures.f;
import static com.fortis.discovery.DiscoveryFixtures.receiptProcessed;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import com.fortis.common.outbox.JdbcOutbox;
import com.fortis.common.outbox.OutboxEvent;
import com.fortis.ingestion.ReceiptRequest;
import com.fortis.ingestion.ReceiptService;
import com.fortis.support.IntegrationTest;
import com.fortis.support.TestUsers;

import tools.jackson.databind.json.JsonMapper;

/**
 * STEP 3 — Receipt -> outbox -> worker -> (mocked) Discovery Agent -> candidate, on real PostgreSQL.
 *
 * @MockitoBean replaces the real DiscoveryClient (HTTP to Python) with a Mockito mock. Each test
 * says what the "agent" answers with when(...).thenReturn(...).
 */
@IntegrationTest
class DiscoveryWorkerIntegrationTest {

    @MockitoBean
    private DiscoveryClient client;

    @Autowired
    private ReceiptService receipts;

    @Autowired
    private DiscoveryWorker worker;

    @Autowired
    private DiscoveryService discovery;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private JsonMapper json;

    @Autowired
    private Clock clock;

    private UUID user;

    @BeforeEach
    void setUp() {
        DiscoveryFixtures.drainOutbox(jdbc);
        user = TestUsers.create(jdbc);
        TestUsers.grantReceiptConsent(jdbc, user);
    }

    @Test
    void aReceiptBecomesACandidateWithAnAuditRow() {
        UUID evidenceId = receiptProcessed(receipts, worker, client, user, CANVA_RECEIPT, completed(canvaFields()));

        // What was sent to the agent: the text, but no user id or evidence id.
        ArgumentCaptor<ExtractionRequest> sent = ArgumentCaptor.forClass(ExtractionRequest.class);
        verify(client).extract(sent.capture());
        assertThat(sent.getValue().text()).isEqualTo(CANVA_RECEIPT);
        assertThat(sent.getValue().toString()).doesNotContain(user.toString(), evidenceId.toString());

        var candidate = jdbc.sql("""
                        SELECT review_status, quality, proposed_fields_json->>'amount' AS amount,
                               proposed_fields_json->'evidence_quotes'->>'amount' AS amount_quote,
                               unknown_fields::text AS unknown, model_id, agent_run_id
                          FROM discovery_candidates WHERE evidence_id = :e AND user_id = :u""")
                .param("e", evidenceId).param("u", user).query().singleRow();
        assertThat(candidate).containsEntry("review_status", "PENDING_USER_REVIEW")
                .containsEntry("quality", "COMPLETE")
                .containsEntry("amount", "110.00")
                .containsEntry("amount_quote", "Total paid: 110.00 MAD")
                .containsEntry("unknown", "[\"charge_date\"]")
                .containsEntry("model_id", "openai/gpt-oss-120b");

        var run = jdbc.sql("SELECT agent_role, status, input_evidence_id, latency_ms, agent_version FROM agent_runs WHERE id = :id")
                .param("id", candidate.get("agent_run_id")).query().singleRow();
        assertThat(run).containsEntry("agent_role", "DISCOVERY").containsEntry("status", "SUCCEEDED")
                .containsEntry("input_evidence_id", evidenceId).containsEntry("latency_ms", 42)
                .containsEntry("agent_version", "discovery-agent-test");

        assertThat(evidenceRow(evidenceId)).containsEntry("status", "EXTRACTED")
                .containsEntry("event_type", "SUBSCRIPTION_CLAIM");
        assertThat(waitingEvents(evidenceId)).isZero();
    }

    @Test
    void anUngroundedFieldIsStoredAsUnknown() {
        Map<String, ExtractionResponse.ExtractedField> fields = canvaFields();
        fields.put("renewal_date", f("2027-01-01", "renews 1 January 2027")); // not in the text

        UUID evidenceId = receiptProcessed(receipts, worker, client, user, CANVA_RECEIPT, completed(fields));

        var row = jdbc.sql("""
                        SELECT quality, unknown_fields::text AS unknown, (proposed_fields_json->'renewal_date') IS NOT NULL AS has_date
                          FROM discovery_candidates WHERE evidence_id = :e""")
                .param("e", evidenceId).query().singleRow();
        assertThat(row).containsEntry("quality", "PARTIAL").containsEntry("unknown", "[\"renewal_date\", \"charge_date\"]")
                .containsEntry("has_date", false);
    }

    @Test
    void noMerchantMeansNeedsReview() {
        Map<String, ExtractionResponse.ExtractedField> fields = canvaFields();
        fields.put("merchant", null);

        UUID evidenceId = receiptProcessed(receipts, worker, client, user, CANVA_RECEIPT, completed(fields));

        assertThat(evidenceRow(evidenceId)).containsEntry("status", "NEEDS_REVIEW");
        assertThat(jdbc.sql("SELECT quality FROM discovery_candidates WHERE evidence_id = :e")
                .param("e", evidenceId).query(String.class).single()).isEqualTo("AMBIGUOUS");
    }

    @Test
    void whenTheAgentAbstainsTheReceiptIsInvalidAndNoCandidateIsMade() {
        UUID evidenceId = receiptProcessed(receipts, worker, client, user, "Synthetic: your parcel has shipped.",
                abstained("NOT_A_SUBSCRIPTION_RECEIPT"));

        assertThat(evidenceRow(evidenceId)).containsEntry("status", "INVALID");
        assertThat(jdbc.sql("SELECT count(*) FROM discovery_candidates WHERE evidence_id = :e")
                .param("e", evidenceId).query(Integer.class).single()).isZero();
        assertThat(jdbc.sql("SELECT abstention_reason FROM agent_runs WHERE input_evidence_id = :e AND status = 'ABSTAINED'")
                .param("e", evidenceId).query(String.class).single()).isEqualTo("NOT_A_SUBSCRIPTION_RECEIPT");
    }

    @Test
    void whenThePythonServiceIsDownTheEventIsRetriedLaterAndNothingIsLost() {
        when(client.extract(any())).thenThrow(new DiscoveryUnavailableException("AI_UNREACHABLE"));
        UUID evidenceId = receipts.receive(user, new ReceiptRequest("key-" + UUID.randomUUID(), CANVA_RECEIPT)).receipt().id();

        assertThat(worker.processDue()).isEqualTo(1);

        var event = jdbc.sql("SELECT retry_count, error_status, processed_at, available_at FROM outbox_events WHERE aggregate_id = :e")
                .param("e", evidenceId).query().singleRow();
        assertThat(event).containsEntry("retry_count", 1).containsEntry("error_status", "AI_UNREACHABLE");
        assertThat(event.get("processed_at")).isNull();
        assertThat(((java.sql.Timestamp) event.get("available_at")).toInstant()).isAfter(Instant.now());
        assertThat(evidenceRow(evidenceId)).containsEntry("status", "RECEIVED"); // untouched, safe
        assertThat(worker.processDue()).isZero(); // not due again yet (backoff)
    }

    @Test
    void anExpiredWorkerCannotOverwriteTheReclaimedResultOrScheduleAnotherRetry() {
        UUID evidenceId = receipts.receive(user, new ReceiptRequest("key-" + UUID.randomUUID(), CANVA_RECEIPT)).receipt().id();
        JdbcOutbox workerA = new JdbcOutbox(jdbc, json, clock);
        JdbcOutbox workerB = new JdbcOutbox(jdbc, json, clock);
        OutboxEvent claimA = workerA.claimDue(OutboxEvent.EventTypes.EVIDENCE_RECEIVED, 1, Duration.ofMinutes(2)).get(0);
        jdbc.sql("UPDATE outbox_events SET available_at = :expired WHERE id = :id")
                .param("expired", clock.instant().minusSeconds(1).atOffset(ZoneOffset.UTC))
                .param("id", claimA.id())
                .update();

        AtomicInteger calls = new AtomicInteger();
        when(client.extract(any())).thenAnswer(invocation -> {
            if (calls.getAndIncrement() == 0) {
                OutboxEvent claimB = workerB.claimDue(OutboxEvent.EventTypes.EVIDENCE_RECEIVED, 1, Duration.ofMinutes(2)).get(0);
                assertThat(claimB.claimToken()).isNotEqualTo(claimA.claimToken());
                assertThat(discovery.process(user, evidenceId, claimB)).isEqualTo(DiscoveryService.Outcome.CANDIDATE_CREATED);
                return abstained("NOT_A_SUBSCRIPTION_RECEIPT");
            }
            return completed(canvaFields());
        });

        assertThat(discovery.process(user, evidenceId, claimA)).isEqualTo(DiscoveryService.Outcome.CLAIM_LOST);
        assertThat(workerA.failWithBackoff(claimA, "STALE_WORKER", DiscoveryWorker.MAX_ATTEMPTS,
                DiscoveryWorker.FIRST_BACKOFF)).isEqualTo(JdbcOutbox.FailureResult.CLAIM_LOST);

        assertThat(evidenceRow(evidenceId)).containsEntry("status", "EXTRACTED");
        var candidate = jdbc.sql("""
                        SELECT quality, proposed_fields_json->>'merchant' AS merchant
                          FROM discovery_candidates WHERE evidence_id = :e""")
                .param("e", evidenceId).query().singleRow();
        assertThat(candidate).containsEntry("quality", "COMPLETE").containsEntry("merchant", "Canva");
        assertThat(jdbc.sql("SELECT count(*) FROM agent_runs WHERE input_evidence_id = :e")
                .param("e", evidenceId).query(Integer.class).single()).isEqualTo(1);

        var event = jdbc.sql("""
                        SELECT retry_count, error_status, processed_at, claim_token
                          FROM outbox_events WHERE id = :id""")
                .param("id", claimA.id()).query().singleRow();
        assertThat(event).containsEntry("retry_count", 0).containsEntry("error_status", null);
        assertThat(event.get("processed_at")).isNotNull();
        assertThat(event.get("claim_token")).isNull();
    }

    @Test
    void afterTooManyFailuresTheWorkerGivesUp() {
        when(client.extract(any())).thenThrow(new DiscoveryUnavailableException("AI_HTTP_503"));
        UUID evidenceId = receipts.receive(user, new ReceiptRequest("key-" + UUID.randomUUID(), CANVA_RECEIPT)).receipt().id();
        jdbc.sql("UPDATE outbox_events SET retry_count = :n WHERE aggregate_id = :e")
                .param("n", DiscoveryWorker.MAX_ATTEMPTS - 1).param("e", evidenceId).update();

        worker.processDue();

        var event = jdbc.sql("SELECT retry_count, error_status, processed_at FROM outbox_events WHERE aggregate_id = :e")
                .param("e", evidenceId).query().singleRow();
        assertThat(event).containsEntry("retry_count", DiscoveryWorker.MAX_ATTEMPTS).containsEntry("error_status", "AI_HTTP_503");
        assertThat(event.get("processed_at")).isNotNull();
    }

    @Test
    void processingTheSameReceiptTwiceCallsTheAgentOnce() {
        when(client.extract(any())).thenReturn(completed(canvaFields()));
        UUID evidenceId = receipts.receive(user, new ReceiptRequest("key-" + UUID.randomUUID(), CANVA_RECEIPT)).receipt().id();

        assertThat(discovery.process(user, evidenceId)).isEqualTo(DiscoveryService.Outcome.CANDIDATE_CREATED);
        assertThat(discovery.process(user, evidenceId)).isEqualTo(DiscoveryService.Outcome.ALREADY_DONE);
        verify(client, times(1)).extract(any());
    }

    @Test
    void anotherUsersIdsFindNoText() {
        when(client.extract(any())).thenReturn(completed(canvaFields()));
        UUID evidenceId = receipts.receive(user, new ReceiptRequest("key-" + UUID.randomUUID(), CANVA_RECEIPT)).receipt().id();
        UUID stranger = TestUsers.create(jdbc);

        assertThat(discovery.process(stranger, evidenceId)).isEqualTo(DiscoveryService.Outcome.NO_TEXT);
        verify(client, times(0)).extract(any());
    }

    private Map<String, Object> evidenceRow(UUID evidenceId) {
        return jdbc.sql("SELECT status, event_type FROM evidence WHERE id = :e").param("e", evidenceId).query().singleRow();
    }

    @Test
    void aRevokeBeforeTheWorkerRunsMeansTheTextNeverGoesToTheAi() {
        UUID evidenceId = receipts.receive(user, new ReceiptRequest("key-" + UUID.randomUUID(), CANVA_RECEIPT)).receipt().id();
        jdbc.sql("UPDATE consents SET revoked_at = now() WHERE user_id = :u AND revoked_at IS NULL").param("u", user).update();

        assertThat(worker.processDue()).isEqualTo(1);

        verify(client, never()).extract(any()); // §8.1: revoked consent => stop
        assertThat(evidenceRow(evidenceId)).containsEntry("status", "INVALID");
        assertThat(waitingEvents(evidenceId)).isZero(); // done, not retried forever
        assertThat(jdbc.sql("SELECT count(*) FROM discovery_candidates WHERE evidence_id = :e")
                .param("e", evidenceId).query(Integer.class).single()).isZero();
    }

    private int waitingEvents(UUID evidenceId) {
        return jdbc.sql("SELECT count(*) FROM outbox_events WHERE aggregate_id = :e AND processed_at IS NULL")
                .param("e", evidenceId).query(Integer.class).single();
    }
}
