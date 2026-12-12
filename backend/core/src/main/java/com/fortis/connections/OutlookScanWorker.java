package com.fortis.connections;

import java.time.Duration;
import java.time.Clock;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.fortis.common.outbox.JdbcOutbox;
import com.fortis.common.outbox.OutboxEvent;

/** Processes only explicit Outlook scan requests; no initial or scheduled scan is ever enqueued. */
@Component
public class OutlookScanWorker {

    private static final Logger log = LoggerFactory.getLogger(OutlookScanWorker.class);
    static final int BATCH = 3;
    static final int MAX_ATTEMPTS = 5;
    static final Duration LEASE = Duration.ofMinutes(5);
    static final Duration FIRST_BACKOFF = Duration.ofMinutes(1);

    private final JdbcOutbox outbox;
    private final OutlookScanService scans;
    private final Clock clock;

    public OutlookScanWorker(JdbcOutbox outbox, OutlookScanService scans, Clock clock) {
        this.outbox = outbox;
        this.scans = scans;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${fortis.workers.poll-interval:PT5S}")
    public void poll() {
        processDue();
    }

    public int processDue() {
        var events = outbox.claimDue(OutboxEvent.EventTypes.OUTLOOK_SCAN_REQUESTED, BATCH, LEASE);
        for (OutboxEvent event : events) {
            handle(event);
        }
        return events.size();
    }

    private void handle(OutboxEvent event) {
        try {
            UUID userId = UUID.fromString(String.valueOf(event.payload().get("userId")));
            UUID connectionId = UUID.fromString(String.valueOf(event.payload().get("connectionId")));
            OutlookScanService.Outcome outcome = scans.scan(userId, connectionId, "MANUAL");
            if (!outbox.markProcessed(event)) {
                return;
            }
            log.info("outlook scan event={} connection={} outcome={}", event.id(), connectionId, outcome);
        } catch (OutlookScanService.ScanUnavailable e) {
            retry(event, e.code(), e.retryAfter());
        } catch (RuntimeException e) {
            log.error("outlook scan event={} failed with {}", event.id(), e.getClass().getName());
            retry(event, "UNEXPECTED_ERROR", null);
        }
    }

    private void retry(OutboxEvent event, String code, Duration retryAfter) {
        int attempt = event.retryCount() + 1;
        if (attempt >= MAX_ATTEMPTS) {
            if (!outbox.giveUp(event, code)) {
                return;
            }
            log.warn("outlook scan event={} attempt {} failed with {} (gave up)", event.id(), attempt, code);
            return;
        }
        Duration backoff = FIRST_BACKOFF.multipliedBy(1L << (attempt - 1));
        if (retryAfter != null && retryAfter.compareTo(backoff) > 0) {
            backoff = retryAfter;
        }
        if (!outbox.markFailed(event, code, clock.instant().plus(backoff))) {
            return;
        }
        log.warn("outlook scan event={} attempt {} failed with {}", event.id(), attempt, code);
    }
}
