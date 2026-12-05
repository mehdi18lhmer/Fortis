package com.fortis.connections;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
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
import com.fortis.consent.ConsentGate;

/**
 * One Gmail scan (ARCHITECTURE.md §3.1 step 2): only billing-like emails, each message at most once.
 *
 *   1. the connection must be live and ACTIVE, and the EMAIL_RECEIPT + DISCOVERY consent active —
 *      otherwise nothing is read from Google at all;
 *   2. a fresh access token from the stored refresh token (in memory only);
 *   3. a bounded Gmail search (BILLING_TERMS, the scan window, at most N messages);
 *   4. each NEW message: its text (GmailMessageText) becomes a receipt — evidence EMAIL_RECEIPT +
 *      evidence_texts + an EVIDENCE_RECEIVED event — so it follows the same Discovery path as a pasted
 *      receipt (Discovery Agent -> "Is this right?" -> the user confirms). A message already seen is
 *      skipped (email_message_refs is unique per connection and message).
 *
 * Google refusing the token (the user removed Fortis in their Google account) marks the connection
 * ERROR: the app asks to reconnect. Other Google failures are retried by the worker.
 */
@Service
public class GmailScanService {

    /** Words of receipts, invoices and renewals, in English, French and Arabic (Gmail search syntax). */
    static final String BILLING_TERMS = "(receipt OR invoice OR subscription OR renewal OR renews OR billing OR payment "
            + "OR membership OR \"your plan\" OR facture OR reçu OR abonnement OR renouvellement OR paiement "
            + "OR إيصال OR فاتورة OR اشتراك OR تجديد)";

    public enum Outcome { COMPLETED, SKIPPED_NOT_LIVE, SKIPPED_NO_CONSENT, TOKEN_REVOKED }

    /** A retryable failure (Google unreachable): the worker tries again later. */
    public static class ScanUnavailable extends RuntimeException {
        public ScanUnavailable() {
            super("GOOGLE_UNAVAILABLE");
        }
    }

    private final GmailSettings settings;
    private final GoogleClient google;
    private final TokenVault vault;
    private final ConnectionRepository connections;
    private final ConsentGate consents;
    private final Workflows workflows;
    private final JdbcClient jdbc;
    private final TransactionTemplate transaction;
    private final Clock clock;
    private final Duration textRetention;

    public GmailScanService(GmailSettings settings, GoogleClient google, TokenVault vault, ConnectionRepository connections,
            ConsentGate consents, Workflows workflows, JdbcClient jdbc, TransactionTemplate transaction, Clock clock,
            @Value("${fortis.evidence.text-retention:P90D}") Duration textRetention) {
        this.settings = settings;
        this.google = google;
        this.vault = vault;
        this.connections = connections;
        this.consents = consents;
        this.workflows = workflows;
        this.jdbc = jdbc;
        this.transaction = transaction;
        this.clock = clock;
        this.textRetention = textRetention;
    }

    static String query(long windowDays) {
        return "newer_than:" + windowDays + "d -category:promotions -category:social " + BILLING_TERMS;
    }

    public Outcome scan(UUID userId, UUID connectionId, String trigger) {
        Optional<ConnectionRepository.Stored> found = connections.find(userId, connectionId);
        if (found.isEmpty() || !found.get().live() || !"ACTIVE".equals(found.get().status())) {
            return Outcome.SKIPPED_NOT_LIVE;
        }
        ConnectionRepository.Stored connection = found.get();
        UUID runId = connections.startScan(userId, connectionId, trigger, clock.instant());
        if (!consents.isActive(userId, ConnectionService.CONSENT_SOURCE, ConnectionService.CONSENT_PURPOSE)) {
            connections.finishScan(userId, runId, "CANCELLED", 0, null, "CONSENT_MISSING", clock.instant());
            return Outcome.SKIPPED_NO_CONSENT;
        }
        Optional<String> refreshToken = vault.read(userId, connection.tokenRef());
        if (refreshToken.isEmpty()) {
            connections.markError(userId, connectionId);
            connections.finishScan(userId, runId, "FAILED", 0, null, "TOKEN_REVOKED", clock.instant());
            return Outcome.TOKEN_REVOKED;
        }

        int seen = 0;
        long newest = 0;
        try {
            String accessToken = google.accessToken(refreshToken.get());
            List<String> ids = google.searchMessageIds(accessToken, query(settings.scanWindowDays()), settings.scanMaxMessages());
            for (String messageId : ids) {
                if (alreadySeen(connectionId, messageId)) {
                    continue;
                }
                GoogleClient.Message message = google.message(accessToken, messageId);
                seen++;
                newest = Math.max(newest, message.internalDateMillis());
                store(userId, connectionId, runId, message);
            }
        } catch (GoogleClient.GoogleException e) {
            connections.finishScan(userId, runId, "FAILED", seen, null, e.code(), clock.instant());
            if (e.revoked()) {
                connections.markError(userId, connectionId);
                return Outcome.TOKEN_REVOKED;
            }
            throw new ScanUnavailable();
        }
        String cursor = newest > 0 ? Long.toString(newest) : null;
        Instant now = clock.instant();
        connections.finishScan(userId, runId, "COMPLETED", seen, cursor, null, now);
        connections.markSynced(userId, connectionId, now, cursor);
        return Outcome.COMPLETED;
    }

    private boolean alreadySeen(UUID connectionId, String messageId) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM email_message_refs WHERE connection_id = :c AND provider_message_id = :m)")
                .param("c", connectionId).param("m", messageId).query(Boolean.class).single();
    }

    /** One message, in one transaction: its ref, and (if it has text) a receipt + the Discovery event. */
    private void store(UUID userId, UUID connectionId, UUID runId, GoogleClient.Message message) {
        Optional<String> text = GmailMessageText.of(message.payload());
        Instant now = clock.instant();
        Instant receivedAt = message.internalDateMillis() > 0 ? Instant.ofEpochMilli(message.internalDateMillis()) : now;
        transaction.executeWithoutResult(tx -> {
            Optional<UUID> ref = jdbc.sql("""
                            INSERT INTO email_message_refs (user_id, connection_id, scan_run_id, provider_message_id, received_at,
                                                            content_sha256, outcome, processed_at)
                            VALUES (:u, :c, :r, :m, :at, :sha, :outcome, :processed)
                            ON CONFLICT (connection_id, provider_message_id) DO NOTHING RETURNING id""")
                    .param("u", userId).param("c", connectionId).param("r", runId).param("m", message.id())
                    .param("at", Timestamp.from(receivedAt)).param("sha", text.map(Sha256::hex).orElse(null))
                    .param("outcome", text.isPresent() ? "PENDING" : "NOT_BILLING")
                    .param("processed", text.isPresent() ? null : Timestamp.from(now))
                    .query(UUID.class).optional();
            if (ref.isEmpty() || text.isEmpty()) {
                return; // seen by a parallel scan, or no readable body
            }
            UUID evidenceId = UUID.randomUUID();
            jdbc.sql("""
                            INSERT INTO evidence (id, user_id, connection_id, source_type, external_id_hash, content_sha256,
                                                  event_type, status, captured_at, evidence_ref, provenance)
                            VALUES (:id, :u, :c, 'EMAIL_RECEIPT', :ext, :sha, 'OTHER', 'RECEIVED', :at, :ref,
                                    '{"channel":"gmail"}'::jsonb)""")
                    .param("id", evidenceId).param("u", userId).param("c", connectionId)
                    // Hashed: the provider message id itself is not kept on the evidence row.
                    .param("ext", Sha256.hex("gmail:" + connectionId + ":" + message.id()))
                    .param("sha", Sha256.hex(text.get())).param("at", Timestamp.from(receivedAt))
                    .param("ref", "evidence_texts:" + evidenceId).update();
            jdbc.sql("""
                            INSERT INTO evidence_texts (evidence_id, user_id, text, retention_until)
                            VALUES (:id, :u, :t, :until)""")
                    .param("id", evidenceId).param("u", userId).param("t", text.get())
                    .param("until", Timestamp.from(now.plus(textRetention))).update();
            jdbc.sql("UPDATE email_message_refs SET evidence_id = :e WHERE user_id = :u AND id = :id")
                    .param("e", evidenceId).param("u", userId).param("id", ref.get()).update();
            workflows.start(Workflow.RECEIPT, userId, evidenceId, "GMAIL", new OutboxEvent.New("evidence-received:" + evidenceId, OutboxEvent.EventTypes.EVIDENCE_RECEIVED,
                    evidenceId, Map.of("evidenceId", evidenceId.toString(), "userId", userId.toString())));
        });
    }
}
