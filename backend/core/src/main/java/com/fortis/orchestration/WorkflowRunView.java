package com.fortis.orchestration;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * GET /v1/workflows: one run and its steps. Only ids, step names and safe codes — no receipt text,
 * no AI output, no prices.
 */
public record WorkflowRunView(
        UUID id,
        String workflow,
        String definitionVersion,
        UUID subjectId,
        String trigger,
        String status,
        String currentStep,
        String outcome,
        Instant startedAt,
        Instant updatedAt,
        Instant finishedAt,
        List<StepView> steps) {

    public record StepView(String step, String kind, String status, int attempts, String errorCode, String outcome,
            Instant startedAt, Instant finishedAt) {
    }

    WorkflowRunView withSteps(List<StepView> s) {
        return new WorkflowRunView(id, workflow, definitionVersion, subjectId, trigger, status, currentStep, outcome,
                startedAt, updatedAt, finishedAt, List.copyOf(s));
    }
}
