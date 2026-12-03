package com.fortis.analysis;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * STEP B — value_assessments (V3): "the ONE stable value label per assessment".
 * Each row records which analysis run and which questionnaire row produced it, and the policy
 * version — so any label can be explained and reproduced later.
 */
@Repository
public class ValueAssessmentRepository {

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public ValueAssessmentRepository(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /** @return the new assessment id */
    public UUID insert(UUID userId, UUID subscriptionId, UUID analysisRunId, UUID questionnaireResponseId,
            ValueAssessResponse.Assessment a, Instant assessedAt) {
        return jdbc.sql("""
                        INSERT INTO value_assessments (user_id, subscription_id, analysis_run_id,
                                                       questionnaire_response_id, level, evidence_quality,
                                                       usage_missing, policy_version, reasons_json, assessed_at)
                        VALUES (:userId, :subscriptionId, :runId, :questionnaireId, :level, :quality,
                                :usageMissing, :policyVersion, CAST(:reasons AS jsonb), :assessedAt)
                        RETURNING id
                        """)
                .param("userId", userId)
                .param("subscriptionId", subscriptionId)
                .param("runId", analysisRunId)
                .param("questionnaireId", questionnaireResponseId)
                .param("level", a.level())
                .param("quality", a.evidenceQuality())
                .param("usageMissing", a.usageMissing())
                .param("policyVersion", a.policyVersion())
                .param("reasons", json.writeValueAsString(a.reasons()))
                .param("assessedAt", assessedAt.atOffset(ZoneOffset.UTC))
                .query(UUID.class)
                .single();
    }

    /** The newest assessment of one subscription, as stored. */
    public record Latest(UUID subscriptionId, String level, String evidenceQuality, boolean usageMissing,
            String policyVersion, List<String> reasons, Instant assessedAt) {
    }

    private static final TypeReference<List<String>> STRINGS = new TypeReference<>() {
    };

    /** The newest assessment of THIS user's subscription, if any. */
    public Optional<Latest> latest(UUID userId, UUID subscriptionId) {
        return jdbc.sql("""
                        SELECT subscription_id, level, evidence_quality, usage_missing, policy_version,
                               reasons_json::text AS reasons, assessed_at
                          FROM value_assessments
                         WHERE user_id = :userId AND subscription_id = :subscriptionId
                         ORDER BY assessed_at DESC, id DESC
                         LIMIT 1
                        """)
                .param("userId", userId)
                .param("subscriptionId", subscriptionId)
                .query((rs, n) -> new Latest(
                        rs.getObject("subscription_id", UUID.class),
                        rs.getString("level"),
                        rs.getString("evidence_quality"),
                        rs.getBoolean("usage_missing"),
                        rs.getString("policy_version"),
                        json.readValue(rs.getString("reasons"), STRINGS),
                        rs.getObject("assessed_at", OffsetDateTime.class).toInstant()))
                .optional();
    }
}
