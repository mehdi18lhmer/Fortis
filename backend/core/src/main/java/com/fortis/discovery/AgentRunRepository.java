package com.fortis.discovery;

import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * The agent_runs audit table (database/migrations V6 + V8; ARCHITECTURE.md §6.2, §11.3
 * "all agent calls have an auditable event/run reference").
 *
 * One row per LLM agent call: which model, which prompt version, how long, what status. NEVER the
 * prompt or the receipt itself — input_ref is only a pointer ("evidence:<id>").
 */
@Repository
public class AgentRunRepository {

    private final JdbcClient jdbc;

    public AgentRunRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * @param status           SUCCEEDED, ABSTAINED, … (CHECK agent_runs_status_valid)
     * @param abstentionReason required when status is ABSTAINED, otherwise null (DB CHECK)
     * @return the new row id
     */
    public UUID insertDiscoveryRun(UUID userId, String requestId, ExtractionResponse.AgentInfo agent,
            String status, String abstentionReason, UUID evidenceId) {
        return jdbc.sql("""
                        INSERT INTO agent_runs (user_id, agent_role, request_id, model_id, prompt_version,
                                                agent_version, status, latency_ms, input_ref,
                                                input_evidence_id, abstention_reason)
                        VALUES (:userId, 'DISCOVERY', :requestId, :modelId, :promptVersion,
                                :agentVersion, :status, :latencyMs, :inputRef,
                                :evidenceId, :abstentionReason)
                        RETURNING id
                        """)
                .param("userId", userId)
                .param("requestId", requestId)
                .param("modelId", orUnknown(agent == null ? null : agent.modelId()))
                .param("promptVersion", orUnknown(agent == null ? null : agent.promptVersion()))
                .param("agentVersion", orUnknown(agent == null ? null : agent.agentVersion()))
                .param("status", status)
                .param("latencyMs", agent == null || agent.latencyMs() == null ? null : Math.max(0, agent.latencyMs()))
                .param("inputRef", "evidence:" + evidenceId)
                .param("evidenceId", evidenceId)
                .param("abstentionReason", abstentionReason)
                .query(UUID.class)
                .single();
    }

    /** The audit columns are NOT NULL; "unreported" says honestly that Python did not tell us. */
    private static String orUnknown(String value) {
        return value == null || value.isBlank() ? "unreported" : value;
    }
}
