package com.fortis.orchestration;

import java.util.List;

import com.fortis.common.outbox.OutboxEvent;

/**
 * The workflows Fortis runs, in ONE place (ARCHITECTURE.md §3.6, ADR 0008). Each is an ordered list
 * of steps. A {@link Kind#JOB} step is done by an outbox worker (its event type is fixed here, so a
 * producer cannot start the wrong job for a step); a {@link Kind#USER_GATE} step waits for the user.
 *
 * <p>V1 rule: a JOB step is either first or right after a USER_GATE. The job that starts it is created
 * by the code that opens the workflow or closes the gate, in the same transaction as that business
 * change. So no hand-off can be lost, and two automatic jobs are never chained without a person in
 * between. A workflow that needs automatic chaining must add a job factory to the orchestrator first.
 */
public enum Workflow {

    /** A receipt (upload or Gmail) → Discovery Agent → the user confirms or rejects → analysis. */
    RECEIPT(
            Step.job("DISCOVERY", OutboxEvent.EventTypes.EVIDENCE_RECEIVED),
            Step.gate("USER_REVIEW"),
            Step.job("ANALYSIS", OutboxEvent.EventTypes.ANALYSIS_REQUESTED)),

    /** Deterministic analysis + value assessment + reminders + overlap notices for one user (daily, questionnaire). */
    ANALYSIS(Step.job("ANALYSIS", OutboxEvent.EventTypes.ANALYSIS_REQUESTED)),

    /** Official price lookup by the Research Agent (ADR 0007). */
    PRICE_CHECK(Step.job("RESEARCH_LOOKUP", OutboxEvent.EventTypes.RESEARCH_LOOKUP_REQUESTED)),

    /** Recent news about one provider, by the Research Agent (ADR 0018). Context only, never billing facts. */
    NEWS_CHECK(Step.job("NEWS_LOOKUP", OutboxEvent.EventTypes.NEWS_CHECK_REQUESTED)),

    /** One Gmail scan; every new receipt it finds starts its own RECEIPT run (ADR 0006). */
    GMAIL_SCAN(Step.job("GMAIL_SCAN", OutboxEvent.EventTypes.GMAIL_SCAN_REQUESTED));

    /** Stored on every run, so a run can be read with the definition it was started with. */
    public static final String DEFINITION_VERSION = "workflows-v1";

    public enum Kind { JOB, USER_GATE }

    /** One step of a workflow. {@code jobType} is the outbox event type of a JOB step, null for a gate. */
    public record Step(String name, Kind kind, String jobType) {
        static Step job(String name, String jobType) {
            return new Step(name, Kind.JOB, jobType);
        }

        static Step gate(String name) {
            return new Step(name, Kind.USER_GATE, null);
        }
    }

    private final List<Step> steps;

    Workflow(Step... steps) {
        this.steps = List.of(steps);
        for (int i = 0; i < this.steps.size(); i++) {
            Step s = this.steps.get(i);
            boolean firstOrAfterGate = i == 0 || this.steps.get(i - 1).kind() == Kind.USER_GATE;
            if (s.kind() == Kind.JOB && !firstOrAfterGate) {
                throw new IllegalStateException(name() + ": job " + s.name() + " must be first or follow a user gate");
            }
            if (s.kind() == Kind.USER_GATE && i == 0) {
                throw new IllegalStateException(name() + ": a workflow cannot start with a user gate");
            }
        }
    }

    public List<Step> steps() {
        return steps;
    }

    /** The first user gate, if any. */
    public int gatePosition() {
        for (int i = 0; i < steps.size(); i++) {
            if (steps.get(i).kind() == Kind.USER_GATE) {
                return i;
            }
        }
        return -1;
    }
}
