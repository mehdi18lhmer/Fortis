package com.fortis.orchestration;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** SQL for workflow_runs / workflow_steps (V13). Every user-facing read is scoped by user id. */
@Repository
class WorkflowRepository {

    record Run(UUID id, UUID userId, String workflow, String status) {
        boolean finished() {
            return "COMPLETED".equals(status) || "FAILED".equals(status);
        }
    }

    record Step(UUID id, int position, String name, String kind, String status, String jobKey) {
        boolean finished() {
            return "SUCCEEDED".equals(status) || "FAILED".equals(status) || "SKIPPED".equals(status);
        }
    }

    private final JdbcClient jdbc;

    WorkflowRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    Optional<UUID> runIdForJob(String jobKey) {
        return jdbc.sql("SELECT run_id FROM workflow_steps WHERE job_key = :k").param("k", jobKey)
                .query(UUID.class).optional();
    }

    UUID insertRun(UUID userId, Workflow workflow, UUID subjectId, String trigger, String firstStep, Instant now) {
        return jdbc.sql("""
                        INSERT INTO workflow_runs (user_id, workflow, definition_version, subject_id, trigger, status,
                                                   current_step, started_at, updated_at)
                        VALUES (:u, :w, :v, :s, :t, 'RUNNING', :step, :now, :now)
                        RETURNING id""")
                .param("u", userId).param("w", workflow.name()).param("v", Workflow.DEFINITION_VERSION)
                .param("s", subjectId).param("t", trigger).param("step", firstStep).param("now", ts(now))
                .query(UUID.class).single();
    }

    void deleteRun(UUID runId) {
        jdbc.sql("DELETE FROM workflow_runs WHERE id = :id").param("id", runId).update();
    }

    /** @return false if another run already owns this job key */
    boolean insertStep(UUID runId, int position, Workflow.Step step, String jobKey) {
        return jdbc.sql("""
                        INSERT INTO workflow_steps (run_id, position, step, kind, status, job_key)
                        VALUES (:r, :p, :n, :k, 'PENDING', :j)
                        ON CONFLICT (job_key) DO NOTHING""")
                .param("r", runId).param("p", position).param("n", step.name()).param("k", step.kind().name())
                .param("j", jobKey).update() == 1;
    }

    Optional<Run> lockRun(UUID runId) {
        return jdbc.sql("SELECT id, user_id, workflow, status FROM workflow_runs WHERE id = :id FOR UPDATE")
                .param("id", runId).query(WorkflowRepository::run).optional();
    }

    Optional<Run> lockLatestRun(Workflow workflow, UUID userId, UUID subjectId) {
        return jdbc.sql("""
                        SELECT id, user_id, workflow, status FROM workflow_runs
                         WHERE workflow = :w AND user_id = :u AND subject_id = :s
                         ORDER BY started_at DESC LIMIT 1 FOR UPDATE""")
                .param("w", workflow.name()).param("u", userId).param("s", subjectId)
                .query(WorkflowRepository::run).optional();
    }

    List<Step> steps(UUID runId) {
        return jdbc.sql("SELECT id, position, step, kind, status, job_key FROM workflow_steps WHERE run_id = :r ORDER BY position")
                .param("r", runId)
                .query((rs, n) -> new Step(rs.getObject("id", UUID.class), rs.getInt("position"), rs.getString("step"),
                        rs.getString("kind"), rs.getString("status"), rs.getString("job_key")))
                .list();
    }

    void stepRunning(UUID stepId, Instant now) {
        jdbc.sql("""
                        UPDATE workflow_steps SET status = 'RUNNING', attempts = attempts + 1, error_code = NULL,
                                                  started_at = COALESCE(started_at, :now)
                         WHERE id = :id""")
                .param("id", stepId).param("now", ts(now)).update();
    }

    void stepRetrying(UUID stepId, String errorCode) {
        jdbc.sql("UPDATE workflow_steps SET status = 'RETRYING', error_code = :e WHERE id = :id")
                .param("id", stepId).param("e", errorCode).update();
    }

    void stepWaiting(UUID stepId, Instant now) {
        jdbc.sql("UPDATE workflow_steps SET status = 'WAITING', started_at = :now WHERE id = :id")
                .param("id", stepId).param("now", ts(now)).update();
    }

    void stepFinished(UUID stepId, String status, String outcome, String errorCode, Instant now) {
        jdbc.sql("""
                        UPDATE workflow_steps SET status = :s, outcome = :o, error_code = :e, finished_at = :now,
                                                  started_at = COALESCE(started_at, :now)
                         WHERE id = :id""")
                .param("id", stepId).param("s", status).param("o", outcome).param("e", errorCode).param("now", ts(now))
                .update();
    }

    void stepQueued(UUID stepId, String jobKey) {
        jdbc.sql("UPDATE workflow_steps SET job_key = :j WHERE id = :id").param("id", stepId).param("j", jobKey).update();
    }

    void skipAfter(UUID runId, int position, Instant now) {
        jdbc.sql("""
                        UPDATE workflow_steps SET status = 'SKIPPED', finished_at = :now
                         WHERE run_id = :r AND position > :p AND status IN ('PENDING', 'WAITING')""")
                .param("r", runId).param("p", position).param("now", ts(now)).update();
    }

    void updateRun(UUID runId, String status, String currentStep, String outcome, Instant now) {
        boolean finished = "COMPLETED".equals(status) || "FAILED".equals(status);
        jdbc.sql("""
                        UPDATE workflow_runs SET status = :s, current_step = :c, outcome = :o, updated_at = :now,
                                                 finished_at = :fin
                         WHERE id = :id""")
                .param("id", runId).param("s", status).param("c", currentStep).param("o", outcome)
                .param("now", ts(now)).param("fin", finished ? ts(now) : null).update();
    }

    // ---- reads for the API (always scoped to the user) ----

    List<WorkflowRunView> recent(UUID userId, int limit) {
        List<WorkflowRunView> runs = jdbc.sql(RUN_SELECT + " WHERE user_id = :u ORDER BY started_at DESC, id LIMIT :l")
                .param("u", userId).param("l", limit).query(WorkflowRepository::view).list();
        return runs.stream().map(r -> r.withSteps(stepViews(r.id()))).toList();
    }

    Optional<WorkflowRunView> find(UUID userId, UUID runId) {
        return jdbc.sql(RUN_SELECT + " WHERE user_id = :u AND id = :id").param("u", userId).param("id", runId)
                .query(WorkflowRepository::view).optional().map(r -> r.withSteps(stepViews(r.id())));
    }

    int deleteFinishedBefore(Instant cutoff) {
        return jdbc.sql("DELETE FROM workflow_runs WHERE finished_at IS NOT NULL AND finished_at < :c")
                .param("c", ts(cutoff)).update();
    }

    private List<WorkflowRunView.StepView> stepViews(UUID runId) {
        return jdbc.sql("""
                        SELECT step, kind, status, attempts, error_code, outcome, started_at, finished_at
                          FROM workflow_steps WHERE run_id = :r ORDER BY position""")
                .param("r", runId)
                .query((rs, n) -> new WorkflowRunView.StepView(rs.getString("step"), rs.getString("kind"),
                        rs.getString("status"), rs.getInt("attempts"), rs.getString("error_code"), rs.getString("outcome"),
                        instant(rs, "started_at"), instant(rs, "finished_at")))
                .list();
    }

    private static final String RUN_SELECT = """
            SELECT id, workflow, definition_version, subject_id, trigger, status, current_step, outcome,
                   started_at, updated_at, finished_at
              FROM workflow_runs""";

    private static WorkflowRunView view(ResultSet rs, int n) throws SQLException {
        return new WorkflowRunView(rs.getObject("id", UUID.class), rs.getString("workflow"), rs.getString("definition_version"),
                rs.getObject("subject_id", UUID.class), rs.getString("trigger"), rs.getString("status"),
                rs.getString("current_step"), rs.getString("outcome"), instant(rs, "started_at"), instant(rs, "updated_at"),
                instant(rs, "finished_at"), List.of());
    }

    private static Run run(ResultSet rs, int n) throws SQLException {
        return new Run(rs.getObject("id", UUID.class), rs.getObject("user_id", UUID.class), rs.getString("workflow"),
                rs.getString("status"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp t = rs.getTimestamp(column);
        return t == null ? null : t.toInstant();
    }

    private static Timestamp ts(Instant i) {
        return i == null ? null : Timestamp.from(i);
    }
}
