package com.fortis.discovery;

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
 * STEP 3 — The background worker that empties the outbox (ARCHITECTURE.md §5, §20 "transactional
 * outbox + scheduled/worker processing first").
 *
 * Every few seconds (fortis.workers.poll-interval) Spring calls poll(). It claims up to
 * BATCH due EVIDENCE_RECEIVED events and, for each one, asks DiscoveryService to process it.
 *
 * Failures are normal (Python restarting, Groq rate limit, network). So:
 *   success            -> markProcessed (done forever)
 *   failure            -> markFailed with a growing wait: 30s, 60s, 120s, 240s … ("exponential backoff")
 *   MAX_ATTEMPTS fails -> giveUp: stop retrying; the row keeps its error code for a human
 *
 * The scheduled poll only runs when fortis.workers.enabled=true (see SchedulingConfig).
 * Tests turn it off and call processDue() themselves, so they control exactly when work happens.
 */
@Component
public class DiscoveryWorker {

    private static final Logger log = LoggerFactory.getLogger(DiscoveryWorker.class);

    static final int BATCH = 10;
    static final int MAX_ATTEMPTS = 6;
    static final Duration LEASE = Duration.ofMinutes(2);
    static final Duration FIRST_BACKOFF = Duration.ofSeconds(30);

    private final JdbcOutbox outbox;
    private final JobReports reports;
    private final DiscoveryService discovery;

    public DiscoveryWorker(JdbcOutbox outbox, DiscoveryService discovery, JobReports reports) {
        this.outbox = outbox;
        this.reports = reports;
        this.discovery = discovery;
    }

    @Scheduled(fixedDelayString = "${fortis.workers.poll-interval:PT5S}")
    public void poll() {
        processDue();
    }

    /** Processes one batch. @return how many events were claimed. */
    public int processDue() {
        var events = outbox.claimDue(OutboxEvent.EventTypes.EVIDENCE_RECEIVED, BATCH, LEASE);
        for (OutboxEvent event : events) {
            handle(event);
        }
        return events.size();
    }

    private void handle(OutboxEvent event) {
        reports.started(event);
        try {
            UUID userId = UUID.fromString(String.valueOf(event.payload().get("userId")));
            UUID evidenceId = UUID.fromString(String.valueOf(event.payload().get("evidenceId")));
            DiscoveryService.Outcome outcome = discovery.process(userId, evidenceId);
            outbox.markProcessed(event.id());
            switch (outcome) {
                case CANDIDATE_CREATED -> reports.succeeded(event, outcome.name()); // next: the user reviews it
                case ALREADY_DONE -> { } // a redelivery: the first delivery already reported
                case ABSTAINED -> reports.endedWorkflow(event, "NOT_A_SUBSCRIPTION");
                default -> reports.endedWorkflow(event, outcome.name()); // NO_TEXT, CONSENT_MISSING
            }
            // Log ids and codes only — never receipt text or extracted values (§13 logging rule).
            log.info("discovery event={} evidence={} outcome={}", event.id(), evidenceId, outcome);
        } catch (DiscoveryUnavailableException e) {
            retryOrGiveUp(event, e.code());
        } catch (RuntimeException e) {
            // Unexpected bug: log the exception TYPE only; its message could contain data.
            log.error("discovery event={} failed with {}", event.id(), e.getClass().getName());
            retryOrGiveUp(event, "UNEXPECTED_ERROR");
        }
    }

    private void retryOrGiveUp(OutboxEvent event, String code) {
        boolean gaveUp = outbox.failWithBackoff(event, code, MAX_ATTEMPTS, FIRST_BACKOFF);
        reports.attemptFailed(event, code, gaveUp);
        if (gaveUp) {
            log.warn("discovery event={} gave up after {} attempts, last error {}", event.id(), event.retryCount() + 1, code);
        } else {
            log.warn("discovery event={} attempt {} failed with {}", event.id(), event.retryCount() + 1, code);
        }
    }
}
