package com.fortis.recommendations;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * agent_runs rows for the Recommendation Agent (V6 + V8; ARCHITECTURE.md §6.2, §11.3 "all agent calls have
 * an auditable event/run reference").
 *
 * ONE row per subscription sent, not one per HTTP call, because the database ties each recommendation to a
 * run about the SAME subscription and assessment (recommendations_agent_subscription_fk and
 * recommendations_agent_assessment_fk), and (agent_role, request_id) is unique.
 *
 * Never the prompt, the facts sent or the explanation: only versions, status, timing and ids.
 */
@Repository
public class RecommendationAgentRunRepository {

    private final JdbcClient jdbc;

    public RecommendationAgentRunRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** @return the new agent_runs id */
    public UUID insert(UUID userId, RecommendationAgent.Proposals proposals, UUID subscriptionId, UUID analysisRunId,
            UUID assessmentId, RecommendationAgent.RunStatus status, Instant now) {
        return jdbc.sql("""
                        INSERT INTO agent_runs (user_id, agent_role, request_id, model_id, prompt_version,
                                                agent_version, status, latency_ms, input_ref,
                                                subscription_id, analysis_run_id, assessment_id, created_at)
                        VALUES (:userId, 'RECOMMENDATION', :requestId, :modelId, :promptVersion,
                                :agentVersion, :status, :latencyMs, :inputRef,
                                :subscriptionId, :analysisRunId, :assessmentId, :now)
                        RETURNING id
                        """)
                .param("userId", userId)
                .param("requestId", proposals.runRequestId(subscriptionId))
                .param("modelId", proposals.modelId())
                .param("promptVersion", proposals.promptVersion())
                .param("agentVersion", proposals.agentVersion())
                .param("status", status.name())
                .param("latencyMs", proposals.latencyMs())
                .param("inputRef", "assessment:" + assessmentId)
                .param("subscriptionId", subscriptionId)
                .param("analysisRunId", analysisRunId)
                .param("assessmentId", assessmentId)
                .param("now", now.atOffset(ZoneOffset.UTC))
                .query(UUID.class)
                .single();
    }
}
