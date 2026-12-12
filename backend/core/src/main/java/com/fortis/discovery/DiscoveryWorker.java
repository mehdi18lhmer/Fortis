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
 * Every few seconds (fortis.workers.poll-interval) Spring calls poll(). It claims one due
 * EVIDENCE_RECEIVED event at a time, up to BATCH per poll, and asks DiscoveryService to process it.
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
        int claimed = 0;
        while (claimed < BATCH) {
            var events = outbox.claimDue(OutboxEvent.EventTypes.EVIDENCE_RECEIVED, 1, LEASE);
            if (events.isEmpty()) {
                break;
            }
            claimed++;
            if (!handle(events.get(0))) {
                break;
            }
        }
        return claimed;
    }

    private boolean handle(OutboxEvent event) {
        reports.started(event);
        try {
            UUID userId = UUID.fromString(String.valueOf(event.payload().get("userId")));
            UUID evidenceId = UUID.fromString(String.valueOf(event.payload().get("evidenceId")));
            DiscoveryService.Outcome outcome = discovery.process(userId, evidenceId, event);
            if (outcome == DiscoveryService.Outcome.CLAIM_LOST) {
                return false;
            }
            switch (outcome) {
                case CANDIDATE_CREATED -> reports.succeeded(event, outcome.name()); // next: the user reviews it
                case ALREADY_DONE -> { } // a redelivery: the first delivery already reported
                case ABSTAINED -> reports.endedWorkflow(event, "NOT_A_SUBSCRIPTION");
                default -> reports.endedWorkflow(event, outcome.name()); // NO_TEXT, CONSENT_MISSING
            }
            // Log ids and codes only — never receipt text or extracted values (§13 logging rule).
            log.info("discovery event={} evidence={} outcome={}", event.id(), evidenceId, outcome);
            return true;
        } catch (DiscoveryUnavailableException e) {
            return retryOrGiveUp(event, e.code());
        } catch (RuntimeException e) {
            // Unexpected bug: log the exception TYPE only; its message could contain data.
            log.error("discovery event={} failed with {}", event.id(), e.getClass().getName());
            return retryOrGiveUp(event, "UNEXPECTED_ERROR");
        }
    }

    private boolean retryOrGiveUp(OutboxEvent event, String code) {
        JdbcOutbox.FailureResult result = outbox.failWithBackoff(event, code, MAX_ATTEMPTS, FIRST_BACKOFF);
        if (result == JdbcOutbox.FailureResult.CLAIM_LOST) {
            return false;
        }
        boolean gaveUp = result == JdbcOutbox.FailureResult.GAVE_UP;
        reports.attemptFailed(event, code, gaveUp);
        if (gaveUp) {
            log.warn("discovery event={} gave up after {} attempts, last error {}", event.id(), event.retryCount() + 1, code);
        } else {
            log.warn("discovery event={} attempt {} failed with {}", event.id(), event.retryCount() + 1, code);
        }
        return true;
    }
}
