package com.fortis.analysis;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import tools.jackson.databind.json.JsonMapper;

/**
 * STEP A — analysis_runs (one row per call to Python) and analysis_results (one row per
 * component and subscription). database/migrations V3.
 *
 * analysis_runs has UNIQUE (user_id, request_id): storing the same request twice is impossible.
 * That is the analysis's idempotency guard, like the idempotency key of a receipt.
 */
@Repository
public class AnalysisRunRepository {

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public AnalysisRunRepository(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public boolean exists(UUID userId, String requestId) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM analysis_runs WHERE user_id = :userId AND request_id = :requestId)")
                .param("userId", userId)
                .param("requestId", requestId)
                .query(Boolean.class)
                .single();
    }

    /**
     * @param componentVersions e.g. {"orchestrator": "orchestrator-v1", "financial": "financial-v1", …}
     * @return the new run id, or empty if this (user, request) was already stored
     */
    public Optional<UUID> insertRun(UUID userId, String requestId, Instant asOf, String timeZone, String status,
            Map<String, String> componentVersions, Instant completedAt) {
        return jdbc.sql("""
                        INSERT INTO analysis_runs (user_id, request_id, as_of, time_zone, run_status,
                                                   component_versions, created_at, completed_at)
                        VALUES (:userId, :requestId, :asOf, :timeZone, :status,
                                CAST(:versions AS jsonb), :asOf, :completedAt)
                        ON CONFLICT ON CONSTRAINT analysis_runs_request_unique DO NOTHING
                        RETURNING id
                        """)
                .param("userId", userId)
                .param("requestId", requestId)
                .param("asOf", asOf.atOffset(ZoneOffset.UTC))
                .param("timeZone", timeZone)
                .param("status", status)
                .param("versions", json.writeValueAsString(componentVersions))
                .param("completedAt", completedAt.atOffset(ZoneOffset.UTC))
                .query(UUID.class)
                .optional();
    }

    /**
     * @param component    FINANCIAL or MONITORING
     * @param result       structured JSON object stored as JSONB (ids, decimal strings, codes)
     * @param completeness COMPLETE, PARTIAL or INSUFFICIENT
     */
    public void insertResult(UUID userId, UUID runId, UUID subscriptionId, String component, Object result,
            String completeness) {
        jdbc.sql("""
                        INSERT INTO analysis_results (user_id, analysis_run_id, subscription_id, component,
                                                      structured_result_json, completeness)
                        VALUES (:userId, :runId, :subscriptionId, :component, CAST(:result AS jsonb), :completeness)
                        """)
                .param("userId", userId)
                .param("runId", runId)
                .param("subscriptionId", subscriptionId)
                .param("component", component)
                .param("result", json.writeValueAsString(result))
                .param("completeness", completeness)
                .update();
    }
}
