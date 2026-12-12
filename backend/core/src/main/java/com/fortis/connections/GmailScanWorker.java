package com.fortis.connections;

import java.time.Duration;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.fortis.common.outbox.JdbcOutbox;
import com.fortis.common.outbox.OutboxEvent;
import com.fortis.orchestration.JobReports;

/**
 * Runs queued Gmail scans (GMAIL_SCAN_REQUESTED), like DiscoveryWorker: success -> processed; Google
 * unreachable -> retry with backoff; MAX_ATTEMPTS -> give up with the error code kept.
 * Logs ids and codes only, never email content or tokens.
 */
@Component
public class GmailScanWorker {

    private static final Logger log = LoggerFactory.getLogger(GmailScanWorker.class);

    static final int BATCH = 3;
    static final int MAX_ATTEMPTS = 5;
    static final Duration LEASE = Duration.ofMinutes(5);
    static final Duration FIRST_BACKOFF = Duration.ofMinutes(1);

    private final JdbcOutbox outbox;
    private final JobReports reports;
    private final GmailScanService scans;

    public GmailScanWorker(JdbcOutbox outbox, GmailScanService scans, JobReports reports) {
        this.outbox = outbox;
        this.reports = reports;
        this.scans = scans;
    }

    @Scheduled(fixedDelayString = "${fortis.workers.poll-interval:PT5S}")
    public void poll() {
        processDue();
    }

    public int processDue() {
        var events = outbox.claimDue(OutboxEvent.EventTypes.GMAIL_SCAN_REQUESTED, BATCH, LEASE);
        for (OutboxEvent event : events) {
            handle(event);
        }
        return events.size();
    }

    private void handle(OutboxEvent event) {
        reports.started(event);
        try {
            UUID userId = UUID.fromString(String.valueOf(event.payload().get("userId")));
            UUID connectionId = UUID.fromString(String.valueOf(event.payload().get("connectionId")));
            String trigger = String.valueOf(event.payload().getOrDefault("trigger", "MANUAL"));
            GmailScanService.Outcome outcome = scans.scan(userId, connectionId, trigger);
            if (!outbox.markProcessed(event)) {
                return;
            }
            reports.succeeded(event, outcome.name());
            log.info("gmail scan event={} connection={} outcome={}", event.id(), connectionId, outcome);
        } catch (GmailScanService.ScanUnavailable e) {
            retry(event, "GOOGLE_UNAVAILABLE");
        } catch (RuntimeException e) {
            log.error("gmail scan event={} failed with {}", event.id(), e.getClass().getName());
            retry(event, "UNEXPECTED_ERROR");
        }
    }

    private void retry(OutboxEvent event, String code) {
        JdbcOutbox.FailureResult result = outbox.failWithBackoff(event, code, MAX_ATTEMPTS, FIRST_BACKOFF);
        if (result == JdbcOutbox.FailureResult.CLAIM_LOST) {
            return;
        }
        boolean gaveUp = result == JdbcOutbox.FailureResult.GAVE_UP;
        reports.attemptFailed(event, code, gaveUp);
        log.warn("gmail scan event={} attempt {} failed with {}{}", event.id(), event.retryCount() + 1, code, gaveUp ? " (gave up)" : "");
    }
}
