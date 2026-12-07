package com.fortis.recommendations;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import tools.jackson.databind.json.JsonMapper;

/**
 * STEP B — recommendations (V4). A recommendation is ONLY a suggestion: requires_user_approval is
 * always true, and nothing here can pay, cancel or change a subscription (§10, §19.10).
 */
@Repository
public class RecommendationRepository {

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public RecommendationRepository(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /**
     * A newer assessment replaces the older suggestion: the open ones (DRAFT or PRESENTED) for this
     * subscription become EXPIRED. Answered ones (ACCEPTED, DISMISSED) stay as history.
     */
    public int expireOpen(UUID userId, UUID subscriptionId, Instant now) {
        return jdbc.sql("""
                        UPDATE recommendations SET status = 'EXPIRED', updated_at = :now
                         WHERE user_id = :userId AND subscription_id = :subscriptionId
                           AND status IN ('DRAFT', 'PRESENTED')
                        """)
                .param("now", now.atOffset(ZoneOffset.UTC))
                .param("userId", userId)
                .param("subscriptionId", subscriptionId)
                .update();
    }

    /**
     * Stores a recommendation WRITTEN BY the Recommendation Agent (ADR 0012), after Python's validators and
     * RecommendationAgent's checks accepted it. Same row as a template, plus who wrote it:
     * model_version + prompt_version (the CHECK recommendations_model_has_prompt needs both) and the
     * agent_runs row about this same subscription and assessment (V8 foreign keys).
     *
     * @param status DRAFT or PRESENTED, decided exactly as for a template (PolicyApprovals), never by the model
     * @return the new id
     */
    public UUID insertFromAgent(UUID userId, UUID subscriptionId, UUID assessmentId, RecommendationDraft draft,
            List<UUID> evidenceIds, String policyVersion, String status, String modelVersion, String promptVersion,
            UUID agentRunId, Instant now) {
        return jdbc.sql("""
                        INSERT INTO recommendations (user_id, subscription_id, assessment_id, action, explanation,
                                                     reason_codes, evidence_refs, requires_user_approval,
                                                     model_version, prompt_version, policy_version, status,
                                                     agent_run_id, created_at, updated_at)
                        VALUES (:userId, :subscriptionId, :assessmentId, :action, :explanation,
                                CAST(:reasons AS jsonb), CAST(:evidence AS jsonb), true,
                                :modelVersion, :promptVersion, :policyVersion, :status,
                                :agentRunId, :now, :now)
                        RETURNING id
                        """)
                .param("userId", userId)
                .param("subscriptionId", subscriptionId)
                .param("assessmentId", assessmentId)
                .param("action", draft.action())
                .param("explanation", draft.explanation())
                .param("reasons", json.writeValueAsString(draft.reasonCodes()))
                .param("evidence", json.writeValueAsString(evidenceIds.stream().map(UUID::toString).toList()))
                .param("modelVersion", modelVersion)
                .param("promptVersion", promptVersion)
                .param("policyVersion", policyVersion)
                .param("status", status)
                .param("agentRunId", agentRunId)
                .param("now", now.atOffset(ZoneOffset.UTC))
                .query(UUID.class)
                .single();
    }

    /**
     * Stores a template recommendation. model_version and prompt_version are NULL: no LLM wrote it
     * (the V4 comment: "NULL when a deterministic template wrote the explanation").
     *
     * @param status DRAFT while the value policy is a draft (not shown to users), else PRESENTED
     * @return the new id
     */
    public UUID insertTemplate(UUID userId, UUID subscriptionId, UUID assessmentId, RecommendationDraft draft,
            List<UUID> evidenceIds, String policyVersion, String status, Instant now) {
        UUID recommendationId = jdbc.sql("""
                        INSERT INTO recommendations (user_id, subscription_id, assessment_id, action, explanation,
                                                     reason_codes, evidence_refs, requires_user_approval,
                                                     model_version, prompt_version, policy_version, status,
                                                     created_at, updated_at)
                        VALUES (:userId, :subscriptionId, :assessmentId, :action, :explanation,
                                CAST(:reasons AS jsonb), CAST(:evidence AS jsonb), true,
                                NULL, NULL, :policyVersion, :status, :now, :now)
                        RETURNING id
                        """)
                .param("userId", userId)
                .param("subscriptionId", subscriptionId)
                .param("assessmentId", assessmentId)
                .param("action", draft.action())
                .param("explanation", draft.explanation())
                .param("reasons", json.writeValueAsString(draft.reasonCodes()))
                .param("evidence", json.writeValueAsString(evidenceIds.stream().map(UUID::toString).toList()))
                .param("policyVersion", policyVersion)
                .param("status", status)
                .param("now", now.atOffset(ZoneOffset.UTC))
                .query(UUID.class)
                .single();
        for (UUID evidenceId : evidenceIds.stream().distinct().toList()) {
            jdbc.sql("""
                            INSERT INTO recommendation_sources (user_id, recommendation_id, evidence_id)
                            VALUES (:userId, :recommendationId, :evidenceId)
                            ON CONFLICT DO NOTHING
                            """)
                    .param("userId", userId)
                    .param("recommendationId", recommendationId)
                    .param("evidenceId", evidenceId)
                    .update();
        }
        return recommendationId;
    }
}
