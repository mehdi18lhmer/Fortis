package com.fortis.connections;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.fortis.common.Sha256;
import com.fortis.orchestration.Workflow;
import com.fortis.orchestration.Workflows;
import com.fortis.common.outbox.OutboxEvent;

/** Persists one authorized mailbox message as evidence for the existing Discovery flow. */
@Service
public class EmailReceiptPipeline {

    private final JdbcClient jdbc;
    private final Workflows workflows;
    private final TransactionTemplate transaction;
    private final Clock clock;
    private final Duration textRetention;

    public EmailReceiptPipeline(JdbcClient jdbc, Workflows workflows, TransactionTemplate transaction, Clock clock,
            @Value("${fortis.evidence.text-retention:P90D}") Duration textRetention) {
        this.jdbc = jdbc;
        this.workflows = workflows;
        this.transaction = transaction;
        this.clock = clock;
        this.textRetention = textRetention;
    }

    public boolean alreadySeen(UUID connectionId, String messageId) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM email_message_refs WHERE connection_id = :c AND provider_message_id = :m)")
                .param("c", connectionId).param("m", messageId).query(Boolean.class).single();
    }

    public void store(UUID userId, UUID connectionId, UUID runId, String provider, String messageId,
            Instant receivedAt, String messageText) {
        Optional<String> text = Optional.ofNullable(messageText).filter(value -> !value.isBlank());
        Instant now = clock.instant();
        transaction.executeWithoutResult(tx -> {
            Optional<UUID> ref = jdbc.sql("""
                            INSERT INTO email_message_refs (user_id, connection_id, scan_run_id, provider_message_id, received_at,
                                                            content_sha256, outcome, processed_at)
                            VALUES (:u, :c, :r, :m, :at, :sha, :outcome, :processed)
                            ON CONFLICT (connection_id, provider_message_id) DO NOTHING RETURNING id""")
                    .param("u", userId).param("c", connectionId).param("r", runId).param("m", messageId)
                    .param("at", Timestamp.from(receivedAt)).param("sha", text.map(Sha256::hex).orElse(null))
                    .param("outcome", text.isPresent() ? "PENDING" : "NOT_BILLING")
                    .param("processed", text.isPresent() ? null : Timestamp.from(now))
                    .query(UUID.class).optional();
            if (ref.isEmpty() || text.isEmpty()) {
                return;
            }
            UUID evidenceId = UUID.randomUUID();
            String channel = switch (provider) {
                case ConnectionRepository.GMAIL -> "gmail";
                case ConnectionRepository.OUTLOOK -> "outlook";
                default -> throw new IllegalArgumentException("Unsupported email provider");
            };
            jdbc.sql("""
                            INSERT INTO evidence (id, user_id, connection_id, source_type, external_id_hash, content_sha256,
                                                  event_type, status, captured_at, evidence_ref, provenance)
                            VALUES (:id, :u, :c, 'EMAIL_RECEIPT', :ext, :sha, 'OTHER', 'RECEIVED', :at, :ref,
                                    CAST(:provenance AS jsonb))""")
                    .param("id", evidenceId).param("u", userId).param("c", connectionId)
                    .param("ext", Sha256.hex(channel + ":" + connectionId + ":" + messageId))
                    .param("sha", Sha256.hex(text.get())).param("at", Timestamp.from(receivedAt))
                    .param("ref", "evidence_texts:" + evidenceId).param("provenance", "{\"channel\":\"" + channel + "\"}")
                    .update();
            jdbc.sql("""
                            INSERT INTO evidence_texts (evidence_id, user_id, text, retention_until)
                            VALUES (:id, :u, :t, :until)""")
                    .param("id", evidenceId).param("u", userId).param("t", text.get())
                    .param("until", Timestamp.from(now.plus(textRetention))).update();
            jdbc.sql("UPDATE email_message_refs SET evidence_id = :e WHERE user_id = :u AND id = :id")
                    .param("e", evidenceId).param("u", userId).param("id", ref.get()).update();
            workflows.start(Workflow.RECEIPT, userId, evidenceId, provider, new OutboxEvent.New("evidence-received:" + evidenceId, OutboxEvent.EventTypes.EVIDENCE_RECEIVED,
                    evidenceId, Map.of("evidenceId", evidenceId.toString(), "userId", userId.toString())));
        });
    }
}
