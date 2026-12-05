package com.fortis.orchestration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import com.fortis.common.outbox.OutboxEvent;

/**
 * What an outbox worker calls to tell the orchestrator how its job went. It NEVER throws: the
 * record is bookkeeping, and a problem writing it must not undo or repeat the real work (that work
 * is already committed, and the hand-offs between steps happen elsewhere, in business transactions).
 */
@Component
public class JobReports {

    private static final Logger log = LoggerFactory.getLogger(JobReports.class);

    private final Orchestrator orchestrator;

    public JobReports(Orchestrator orchestrator) {
        this.orchestrator = orchestrator;
    }

    public void started(OutboxEvent job) {
        safely(job, "started", () -> orchestrator.jobStarted(job.idempotencyKey()));
    }

    /** The job is done and the workflow goes on (to a user gate, or it was the last step). */
    public void succeeded(OutboxEvent job, String outcome) {
        safely(job, "succeeded", () -> orchestrator.jobSucceeded(job.idempotencyKey(), outcome, false));
    }

    /** The job is done and nothing else in the workflow applies (e.g. not a subscription receipt). */
    public void endedWorkflow(OutboxEvent job, String outcome) {
        safely(job, "ended", () -> orchestrator.jobSucceeded(job.idempotencyKey(), outcome, true));
    }

    public void retrying(OutboxEvent job, String errorCode) {
        safely(job, "retrying", () -> orchestrator.jobRetrying(job.idempotencyKey(), errorCode));
    }

    public void failed(OutboxEvent job, String errorCode) {
        safely(job, "failed", () -> orchestrator.jobFailed(job.idempotencyKey(), errorCode));
    }

    /** started / retrying / failed in one call, after outbox.failWithBackoff told whether it gave up. */
    public void attemptFailed(OutboxEvent job, String errorCode, boolean gaveUp) {
        if (gaveUp) {
            failed(job, errorCode);
        } else {
            retrying(job, errorCode);
        }
    }

    private void safely(OutboxEvent job, String what, Runnable report) {
        try {
            report.run();
        } catch (RuntimeException e) {
            log.warn("workflow report {} for event={} not recorded: {}", what, job.id(), e.getClass().getName());
        }
    }
}
