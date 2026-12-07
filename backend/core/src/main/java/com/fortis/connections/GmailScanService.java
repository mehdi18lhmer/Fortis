package com.fortis.connections;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.stereotype.Service;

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
    private final EmailReceiptPipeline receiptPipeline;
    private final Clock clock;

    public GmailScanService(GmailSettings settings, GoogleClient google, TokenVault vault, ConnectionRepository connections,
            ConsentGate consents, EmailReceiptPipeline receiptPipeline, Clock clock) {
        this.settings = settings;
        this.google = google;
        this.vault = vault;
        this.connections = connections;
        this.consents = consents;
        this.receiptPipeline = receiptPipeline;
        this.clock = clock;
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
        if (!consents.isActiveForProvider(userId, ConnectionService.CONSENT_SOURCE,
                ConnectionService.CONSENT_PURPOSE, ConnectionRepository.GMAIL)) {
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
                if (receiptPipeline.alreadySeen(connectionId, messageId)) {
                    continue;
                }
                GoogleClient.Message message = google.message(accessToken, messageId);
                seen++;
                newest = Math.max(newest, message.internalDateMillis());
                Instant receivedAt = message.internalDateMillis() > 0
                        ? Instant.ofEpochMilli(message.internalDateMillis()) : clock.instant();
                receiptPipeline.store(userId, connectionId, runId, ConnectionRepository.GMAIL, message.id(),
                        receivedAt, GmailMessageText.of(message.payload()).orElse(null));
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

}
