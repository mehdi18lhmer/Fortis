package com.fortis.analysis;

import java.time.Duration;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.fortis.common.ai.AiServiceException;
import com.fortis.common.outbox.JdbcOutbox;
import com.fortis.common.outbox.OutboxEvent;
import com.fortis.orchestration.JobReports;

/**
 * STEP A — Empties the ANALYSIS_REQUESTED events from the outbox (same pattern as
 * DiscoveryWorker). Two things produce them:
 *   - DiscoveryReviewService.confirm(): a subscription was just created or updated;
 *   - DailyAnalysisScheduler: once a day, so reminders that become due over time are found.
 *
 * requestId = "analysis:" + the outbox event id. The event id never changes, so if the same event
 * is processed twice (e.g. after a crash), analysis_runs refuses the second copy: no double reminders.
 */
@Component
public class AnalysisWorker {

    private static final Logger log = LoggerFactory.getLogger(AnalysisWorker.class);

    static final int BATCH = 10;
    static final int MAX_ATTEMPTS = 6;
    static final Duration LEASE = Duration.ofMinutes(2);
    static final Duration FIRST_BACKOFF = Duration.ofSeconds(30);

    private final JdbcOutbox outbox;
    private final JobReports reports;
    private final AnalysisService analysis;

    public AnalysisWorker(JdbcOutbox outbox, AnalysisService analysis, JobReports reports) {
        this.outbox = outbox;
        this.reports = reports;
        this.analysis = analysis;
    }

    @Scheduled(fixedDelayString = "${fortis.workers.poll-interval:PT5S}")
    public void poll() {
        processDue();
    }

    /** Processes one batch. @return how many events were claimed. */
    public int processDue() {
        var events = outbox.claimDue(OutboxEvent.EventTypes.ANALYSIS_REQUESTED, BATCH, LEASE);
        for (OutboxEvent event : events) {
            handle(event);
        }
        return events.size();
    }

    private void handle(OutboxEvent event) {
        reports.started(event);
        try {
            UUID userId = UUID.fromString(String.valueOf(event.payload().get("userId")));
            AnalysisService.Outcome outcome = analysis.run(userId, "analysis:" + event.id());
            if (!outbox.markProcessed(event)) {
                return;
            }
            reports.succeeded(event, outcome.status());
            log.info("analysis event={} outcome={} queued={} cancelled={} assessed={}", event.id(), outcome.status(),
                    outcome.remindersQueued(), outcome.remindersCancelled(), outcome.assessments());
        } catch (AiServiceException e) {
            retry(event, e.code());
        } catch (RuntimeException e) {
            log.error("analysis event={} failed with {}", event.id(), e.getClass().getName());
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
        log.warn("analysis event={} attempt {} failed with {}{}", event.id(), event.retryCount() + 1, code,
                gaveUp ? " (gave up)" : "");
    }
}
