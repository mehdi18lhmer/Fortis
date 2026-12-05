package com.fortis.orchestration;

import java.util.UUID;

import com.fortis.common.outbox.Outbox;
import com.fortis.common.outbox.OutboxEvent;

/**
 * How business code starts a workflow or answers its user gate. Call it INSIDE the transaction of
 * the business change (receipt saved, discovery confirmed, ...): the run, its steps and the job's
 * outbox event are then saved together with that change, or not at all.
 */
public interface Workflows {

    /**
     * Opens a run of {@code workflow} and queues its first job. Idempotent on the job's key: calling it
     * again with the same key does nothing (the outbox ignores the event too).
     *
     * @param subjectId what the run is about (evidence id, user id, lookup id, connection id)
     * @param trigger   why it started, a code such as UPLOAD, GMAIL, DAILY
     * @param firstJob  the outbox event for the first step; its type must be that step's job type
     */
    void start(Workflow workflow, UUID userId, UUID subjectId, String trigger, OutboxEvent.New firstJob);

    /**
     * The user answered the workflow's gate (e.g. confirmed or rejected a discovery). With
     * {@code nextJob} the run continues with the step after the gate; with null it ends here.
     * Runs started before the orchestrator existed have no record: the job is still queued.
     *
     * @param decision a safe code, e.g. CONFIRMED, CORRECTED, REJECTED
     */
    void continueAfterUser(Workflow workflow, UUID userId, UUID subjectId, String decision, OutboxEvent.New nextJob);

    /** No record, only the outbox: for unit tests that build a service without Spring. */
    static Workflows untracked(Outbox outbox) {
        return new Workflows() {
            @Override
            public void start(Workflow workflow, UUID userId, UUID subjectId, String trigger, OutboxEvent.New firstJob) {
                outbox.add(firstJob);
            }

            @Override
            public void continueAfterUser(Workflow workflow, UUID userId, UUID subjectId, String decision,
                    OutboxEvent.New nextJob) {
                if (nextJob != null) {
                    outbox.add(nextJob);
                }
            }
        };
    }
}
