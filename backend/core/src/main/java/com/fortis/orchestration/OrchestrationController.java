package com.fortis.orchestration;

import java.util.List;
import java.util.UUID;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.fortis.common.security.CurrentUser;

/**
 * ARCHITECTURE.md §11.1, what the orchestrator did for the logged-in user:
 *   GET /v1/workflows?limit=20   the user's latest runs with their steps (limit 1–50)
 *   GET /v1/workflows/{id}       one run; 404 if it is not the user's
 */
@RestController
public class OrchestrationController {

    private final WorkflowRepository repository;
    private final CurrentUser currentUser;

    public OrchestrationController(WorkflowRepository repository, CurrentUser currentUser) {
        this.repository = repository;
        this.currentUser = currentUser;
    }

    @GetMapping("/v1/workflows")
    public List<WorkflowRunView> recent(@RequestParam(defaultValue = "20") int limit) {
        return repository.recent(currentUser.id(), Math.clamp(limit, 1, 50));
    }

    @GetMapping("/v1/workflows/{id}")
    public WorkflowRunView one(@PathVariable UUID id) {
        return repository.find(currentUser.id(), id).orElseThrow(WorkflowNotFoundException::new);
    }
}
