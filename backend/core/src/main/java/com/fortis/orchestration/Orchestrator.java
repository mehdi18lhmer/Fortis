package com.fortis.orchestration;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.regex.Pattern;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fortis.common.outbox.Outbox;
import com.fortis.common.outbox.OutboxEvent;

/**
 * The Fortis orchestrator (ARCHITECTURE.md §3.6, ADR 0008): the one place that knows the workflows
 * ({@link Workflow}), opens runs, queues each step's job, waits at user gates, and records what every
 * step did. It is a workflow, not an autonomous agent: it never decides anything about the user's
 * money and never calls an AI itself.
 *
 * <p>How a run moves:
 * <ul>
 *   <li>{@link #start}: by the business code that opens the workflow, in ITS transaction (run + all
 *       steps + first job's outbox event, all or nothing).</li>
 *   <li>Job steps are done by the existing outbox workers, which report through {@link JobReports}
 *       (started, succeeded, ended the workflow early, retrying, failed). A report finds its step by
 *       the outbox event's idempotency key.</li>
 *   <li>{@link #continueAfterUser}: by the code that handles the user's answer at a gate, in its
 *       transaction (gate closed + next job queued together).</li>
 * </ul>
 * Each change locks the run row, so a worker report and a user's answer cannot overwrite each other.
 * Reports arriving late or twice (outbox redelivery) are ignored once a step is finished.
 */
@Service
public class Orchestrator implements Workflows {

    private static final Pattern TRIGGER = Pattern.compile("^[A-Z_]{1,40}$");

    private final WorkflowRepository repository;
    private final Outbox outbox;
    private final Clock clock;

    public Orchestrator(WorkflowRepository repository, Outbox outbox, Clock clock) {
        this.repository = repository;
        this.outbox = outbox;
        this.clock = clock;
    }

    @Override
    @Transactional
    public void start(Workflow workflow, UUID userId, UUID subjectId, String trigger, OutboxEvent.New firstJob) {
        Workflow.Step first = workflow.steps().get(0);
        requireJobFor(workflow, first, firstJob);
        if (!TRIGGER.matcher(trigger).matches()) {
            throw new IllegalArgumentException("trigger must be an upper-case code");
        }
        if (repository.runIdForJob(firstJob.idempotencyKey()).isEmpty()) {
            Instant now = clock.instant();
            UUID runId = repository.insertRun(userId, workflow, subjectId, trigger, first.name(), now);
            if (repository.insertStep(runId, 0, first, firstJob.idempotencyKey())) {
                List<Workflow.Step> steps = workflow.steps();
                for (int i = 1; i < steps.size(); i++) {
                    repository.insertStep(runId, i, steps.get(i), null);
                }
            } else {
                repository.deleteRun(runId); // a parallel start with the same job won
            }
        }
        outbox.add(firstJob); // idempotent on the same key
    }

    @Override
    @Transactional
    public void continueAfterUser(Workflow workflow, UUID userId, UUID subjectId, String decision, OutboxEvent.New nextJob) {
        int gate = workflow.gatePosition();
        if (gate < 0) {
            throw new IllegalArgumentException(workflow + " has no user gate");
        }
        if (nextJob != null) {
            if (gate + 1 >= workflow.steps().size()) {
                throw new IllegalArgumentException(workflow + " has no step after its gate");
            }
            requireJobFor(workflow, workflow.steps().get(gate + 1), nextJob);
        }
        Optional<WorkflowRepository.Run> found = repository.lockLatestRun(workflow, userId, subjectId);
        if (found.isPresent() && !found.get().finished()) {
            UUID runId = found.get().id();
            List<WorkflowRepository.Step> steps = repository.steps(runId);
            WorkflowRepository.Step gateStep = steps.get(gate);
            if (!gateStep.finished()) {
                Instant now = clock.instant();
                for (WorkflowRepository.Step before : steps.subList(0, gate)) {
                    if (!before.finished()) { // the job's own report was missed; the user's answer proves it ran
                        repository.stepFinished(before.id(), "SUCCEEDED", null, null, now);
                    }
                }
                String code = code(decision);
                repository.stepFinished(gateStep.id(), "SUCCEEDED", code, null, now);
                if (nextJob == null) {
                    repository.skipAfter(runId, gate, now);
                    repository.updateRun(runId, "COMPLETED", gateStep.name(), code, now);
                } else {
                    WorkflowRepository.Step next = steps.get(gate + 1);
                    repository.stepQueued(next.id(), nextJob.idempotencyKey());
                    repository.updateRun(runId, "RUNNING", next.name(), null, now);
                }
            }
        }
        if (nextJob != null) {
            outbox.add(nextJob);
        }
    }

    // ---- job reports (called through JobReports by the outbox workers) ----

    @Transactional
    public void jobStarted(String jobKey) {
        onStep(jobKey, (ctx) -> {
            if ("PENDING".equals(ctx.step.status()) || "RETRYING".equals(ctx.step.status())) {
                repository.stepRunning(ctx.step.id(), ctx.now);
                repository.updateRun(ctx.run.id(), "RUNNING", ctx.step.name(), null, ctx.now);
            }
        });
    }

    /**
     * The job finished. With {@code endsWorkflow} the run stops here (e.g. "not a subscription
     * receipt"); otherwise it moves to the next step, which in V1 is always a user gate or the end.
     */
    @Transactional
    public void jobSucceeded(String jobKey, String outcome, boolean endsWorkflow) {
        onStep(jobKey, (ctx) -> {
            String code = code(outcome);
            repository.stepFinished(ctx.step.id(), "SUCCEEDED", code, null, ctx.now);
            int next = ctx.step.position() + 1;
            if (endsWorkflow || next >= ctx.steps.size()) {
                repository.skipAfter(ctx.run.id(), ctx.step.position(), ctx.now);
                repository.updateRun(ctx.run.id(), "COMPLETED", ctx.step.name(), code, ctx.now);
                return;
            }
            WorkflowRepository.Step nextStep = ctx.steps.get(next);
            if (!Workflow.Kind.USER_GATE.name().equals(nextStep.kind())) {
                // Workflow's constructor forbids this; kept as a guard if the definition changes.
                throw new IllegalStateException("automatic job chaining is not supported in " + Workflow.DEFINITION_VERSION);
            }
            repository.stepWaiting(nextStep.id(), ctx.now);
            repository.updateRun(ctx.run.id(), "WAITING_FOR_USER", nextStep.name(), null, ctx.now);
        });
    }

    @Transactional
    public void jobRetrying(String jobKey, String errorCode) {
        onStep(jobKey, (ctx) -> {
            repository.stepRetrying(ctx.step.id(), code(errorCode));
            repository.updateRun(ctx.run.id(), "RUNNING", ctx.step.name(), null, ctx.now);
        });
    }

    @Transactional
    public void jobFailed(String jobKey, String errorCode) {
        onStep(jobKey, (ctx) -> {
            String code = code(errorCode);
            repository.stepFinished(ctx.step.id(), "FAILED", null, code, ctx.now);
            repository.skipAfter(ctx.run.id(), ctx.step.position(), ctx.now);
            repository.updateRun(ctx.run.id(), "FAILED", ctx.step.name(), code, ctx.now);
        });
    }

    private record Ctx(WorkflowRepository.Run run, List<WorkflowRepository.Step> steps, WorkflowRepository.Step step,
            Instant now) {
    }

    /** Runs {@code change} on the unfinished step owning this job, with its run locked. Unknown/finished: ignored. */
    private void onStep(String jobKey, Consumer<Ctx> change) {
        Optional<UUID> runId = repository.runIdForJob(jobKey);
        if (runId.isEmpty()) {
            return; // an event from before the orchestrator, or a run deleted with its user
        }
        Optional<WorkflowRepository.Run> run = repository.lockRun(runId.get());
        if (run.isEmpty() || run.get().finished()) {
            return;
        }
        List<WorkflowRepository.Step> steps = repository.steps(runId.get());
        steps.stream().filter(s -> jobKey.equals(s.jobKey()) && !s.finished()).findFirst()
                .ifPresent(step -> change.accept(new Ctx(run.get(), steps, step, clock.instant())));
    }

    private static void requireJobFor(Workflow workflow, Workflow.Step step, OutboxEvent.New job) {
        if (step.kind() != Workflow.Kind.JOB || !step.jobType().equals(job.eventType())) {
            throw new IllegalArgumentException(workflow + "." + step.name() + " cannot be done by a " + job.eventType() + " job");
        }
    }

    /** A safe code for the database: upper case, [A-Z0-9_], at most 60 characters; null if empty. */
    static String code(String raw) {
        if (raw == null) {
            return null;
        }
        String c = raw.strip().toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9_]", "_");
        c = c.length() > 60 ? c.substring(0, 60) : c;
        return c.isEmpty() ? null : c;
    }
}
