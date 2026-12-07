package com.fortis.connections;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import org.springframework.stereotype.Service;

import com.fortis.consent.ConsentGate;

@Service
public class OutlookScanService {

    private static final List<String> BILLING_TERMS = List.of(
            "receipt", "invoice", "subscription", "renewal", "billing", "payment",
            "facture", "abonnement", "renouvellement", "paiement", "فاتورة", "اشتراك");

    public enum Outcome { COMPLETED, SKIPPED_NOT_LIVE, SKIPPED_NO_CONSENT, TOKEN_REVOKED }

    public static class ScanUnavailable extends RuntimeException {
        private final String code;
        private final Duration retryAfter;

        ScanUnavailable(String code, Duration retryAfter) {
            super(code);
            this.code = code;
            this.retryAfter = retryAfter;
        }

        public String code() {
            return code;
        }

        public Duration retryAfter() {
            return retryAfter;
        }
    }

    private final OutlookSettings settings;
    private final OutlookConnectionService outlook;
    private final MicrosoftClient microsoft;
    private final TokenVault vault;
    private final ConnectionRepository connections;
    private final ConsentGate consents;
    private final EmailReceiptPipeline receiptPipeline;
    private final Clock clock;

    public OutlookScanService(OutlookSettings settings, OutlookConnectionService outlook, MicrosoftClient microsoft,
            TokenVault vault, ConnectionRepository connections, ConsentGate consents,
            EmailReceiptPipeline receiptPipeline, Clock clock) {
        this.settings = settings;
        this.outlook = outlook;
        this.microsoft = microsoft;
        this.vault = vault;
        this.connections = connections;
        this.consents = consents;
        this.receiptPipeline = receiptPipeline;
        this.clock = clock;
    }

    public Outcome scan(UUID userId, UUID connectionId, String trigger) {
        Optional<ConnectionRepository.Stored> found = connections.find(userId, connectionId);
        if (found.isEmpty() || !found.get().live() || !"ACTIVE".equals(found.get().status())
                || !ConnectionRepository.OUTLOOK.equals(found.get().provider())) {
            return Outcome.SKIPPED_NOT_LIVE;
        }
        ConnectionRepository.Stored connection = found.get();
        UUID runId = connections.startScan(userId, connectionId, trigger, clock.instant());
        if (!consented(userId)) {
            connections.finishScan(userId, runId, "CANCELLED", 0, null, "CONSENT_MISSING", clock.instant());
            return Outcome.SKIPPED_NO_CONSENT;
        }
        Optional<String> refreshToken = connection.tokenRef() == null
                ? Optional.empty()
                : vault.read(userId, connection.tokenRef());
        if (refreshToken.isEmpty()) {
            connections.markError(userId, connectionId);
            connections.finishScan(userId, runId, "FAILED", 0, null, "TOKEN_REVOKED", clock.instant());
            return Outcome.TOKEN_REVOKED;
        }

        int seen = 0;
        Instant newest = null;
        try {
            requireAuthorized(userId, connectionId, connection.tokenRef());
            OutlookConnectionService.ScanAccess access = outlook.accessToken(userId, connection, refreshToken.get());
            Instant cutoff = clock.instant().minus(Duration.ofDays(settings.scanWindowDays()));
            Map<String, MicrosoftClient.MessageSummary> matches = new LinkedHashMap<>();
            for (String term : BILLING_TERMS) {
                requireAuthorized(userId, connectionId, access.tokenRef());
                for (MicrosoftClient.MessageSummary summary : microsoft.searchInbox(
                        access.accessToken(), term, settings.scanMaxMessages())) {
                    if (!summary.receivedAt().isBefore(cutoff) && !summary.receivedAt().isAfter(clock.instant())) {
                        matches.putIfAbsent(summary.id(), summary);
                    }
                }
            }
            List<MicrosoftClient.MessageSummary> selected = matches.values().stream()
                    .sorted(Comparator.comparing(MicrosoftClient.MessageSummary::receivedAt).reversed())
                    .limit(settings.scanMaxMessages()).toList();
            for (MicrosoftClient.MessageSummary summary : selected) {
                if (receiptPipeline.alreadySeen(connectionId, summary.id())) {
                    continue;
                }
                requireAuthorized(userId, connectionId, access.tokenRef());
                MicrosoftClient.Message message = microsoft.message(access.accessToken(), summary);
                requireAuthorized(userId, connectionId, access.tokenRef());
                seen++;
                newest = newest == null || message.receivedAt().isAfter(newest) ? message.receivedAt() : newest;
                receiptPipeline.store(userId, connectionId, runId, ConnectionRepository.OUTLOOK,
                        message.id(), message.receivedAt(), message.text());
            }
            requireAuthorized(userId, connectionId, access.tokenRef());
        } catch (ScanCancelled e) {
            connections.finishScan(userId, runId, "CANCELLED", seen, newest == null ? null : newest.toString(),
                    e.code, clock.instant());
            return e.outcome;
        } catch (MicrosoftClient.MicrosoftException e) {
            connections.finishScan(userId, runId, "FAILED", seen, newest == null ? null : newest.toString(),
                    e.code(), clock.instant());
            if (e.revoked()) {
                connections.markError(userId, connectionId);
                return Outcome.TOKEN_REVOKED;
            }
            throw new ScanUnavailable(e.code(), e.retryAfter());
        }
        Instant now = clock.instant();
        String cursor = newest == null ? null : newest.toString();
        connections.finishScan(userId, runId, "COMPLETED", seen, cursor, null, now);
        connections.markSynced(userId, connectionId, now, cursor);
        return Outcome.COMPLETED;
    }

    private void requireAuthorized(UUID userId, UUID connectionId, String tokenRef) {
        if (!consented(userId)) {
            throw new ScanCancelled("CONSENT_MISSING", Outcome.SKIPPED_NO_CONSENT);
        }
        boolean current = connections.find(userId, connectionId)
                .filter(connection -> connection.live() && "ACTIVE".equals(connection.status())
                        && ConnectionRepository.OUTLOOK.equals(connection.provider())
                        && Objects.equals(connection.tokenRef(), tokenRef))
                .isPresent();
        if (!current) {
            throw new ScanCancelled("CONNECTION_CHANGED", Outcome.SKIPPED_NOT_LIVE);
        }
        if (vault.read(userId, tokenRef).isEmpty()) {
            throw new ScanCancelled("TOKEN_REVOKED", Outcome.TOKEN_REVOKED);
        }
    }

    private static class ScanCancelled extends RuntimeException {
        private final String code;
        private final Outcome outcome;

        ScanCancelled(String code, Outcome outcome) {
            this.code = code;
            this.outcome = outcome;
        }
    }

    private boolean consented(UUID userId) {
        return consents.isActiveForProvider(userId, ConnectionService.CONSENT_SOURCE,
                ConnectionService.CONSENT_PURPOSE, ConnectionRepository.OUTLOOK);
    }
}
