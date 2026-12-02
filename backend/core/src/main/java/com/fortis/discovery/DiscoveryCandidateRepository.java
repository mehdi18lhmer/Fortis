package com.fortis.discovery;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * Storage for discovery_candidates (database/migrations V7 + V8).
 *
 * proposed_fields_json holds the known fields as plain values (same shape as the seed data),
 * plus one extra key "evidence_quotes" with the receipt words that support each field:
 *   {"merchant": "Canva", "amount": "110.00", …, "evidence_quotes": {"merchant": "Canva Pro", …}}
 */
@Repository
public class DiscoveryCandidateRepository {

    static final String QUOTES_KEY = "evidence_quotes";
    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {
    };
    private static final TypeReference<List<String>> LIST = new TypeReference<>() {
    };
    private static final String COLUMNS = """
            id, user_id, evidence_id, proposed_fields_json::text AS fields, unknown_fields::text AS unknown,
            quality, review_status, subscription_id, created_at""";

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public DiscoveryCandidateRepository(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /**
     * Saves the proposal for one evidence row. The unique index candidates_one_per_evidence_idx
     * allows ONE candidate per evidence: a second insert for the same evidence does nothing.
     *
     * @return true if a row was inserted
     */
    public boolean insert(UUID userId, UUID evidenceId, ExtractionValidator.ValidatedExtraction extraction,
            String extractionVersion, String modelId, UUID agentRunId) {
        Map<String, Object> proposed = new LinkedHashMap<>(extraction.fields());
        proposed.put(QUOTES_KEY, extraction.quotes());
        return jdbc.sql("""
                        INSERT INTO discovery_candidates
                               (user_id, evidence_id, proposed_fields_json, unknown_fields, quality,
                                extraction_version, model_id, agent_run_id)
                        VALUES (:userId, :evidenceId, CAST(:fields AS jsonb), CAST(:unknown AS jsonb), :quality,
                                :version, :modelId, :agentRunId)
                        ON CONFLICT (user_id, evidence_id) WHERE evidence_id IS NOT NULL DO NOTHING
                        """)
                .param("userId", userId)
                .param("evidenceId", evidenceId)
                .param("fields", json.writeValueAsString(proposed))
                .param("unknown", json.writeValueAsString(extraction.unknownFields()))
                .param("quality", extraction.quality().name())
                .param("version", extractionVersion)
                .param("modelId", modelId)
                .param("agentRunId", agentRunId)
                .update() == 1;
    }

    public boolean existsForEvidence(UUID userId, UUID evidenceId) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM discovery_candidates WHERE user_id = :userId AND evidence_id = :evidenceId)")
                .param("userId", userId)
                .param("evidenceId", evidenceId)
                .query(Boolean.class)
                .single();
    }

    /** The user's proposals still waiting for a decision, newest first. */
    public List<DiscoveryCandidate> findPending(UUID userId) {
        return jdbc.sql("SELECT " + COLUMNS + """
                         FROM discovery_candidates
                        WHERE user_id = :userId AND review_status = 'PENDING_USER_REVIEW'
                        ORDER BY created_at DESC, id
                        """)
                .param("userId", userId)
                .query(this::mapRow)
                .list();
    }

    /**
     * Reads one of THIS user's candidates and LOCKS its row until the transaction ends
     * (SELECT ... FOR UPDATE). Why lock? If the user double-taps "Confirm", two requests arrive
     * together. The second one waits here until the first commits, then sees the status is no
     * longer PENDING — so the candidate cannot create two subscriptions.
     * Must be called inside a @Transactional method.
     */
    public Optional<DiscoveryCandidate> lockForReview(UUID userId, UUID candidateId) {
        return jdbc.sql("SELECT " + COLUMNS + """
                         FROM discovery_candidates
                        WHERE id = :id AND user_id = :userId
                        FOR UPDATE
                        """)
                .param("id", candidateId)
                .param("userId", userId)
                .query(this::mapRow)
                .optional();
    }

    /** Records the user's decision. subscriptionId is required for CONFIRMED/CORRECTED (DB CHECK). */
    public void markReviewed(UUID userId, UUID candidateId, String reviewStatus, UUID subscriptionId, Instant reviewedAt) {
        jdbc.sql("""
                        UPDATE discovery_candidates
                           SET review_status = :status, subscription_id = :subscriptionId, reviewed_at = :reviewedAt
                         WHERE id = :id AND user_id = :userId
                        """)
                .param("status", reviewStatus)
                .param("subscriptionId", subscriptionId)
                .param("reviewedAt", reviewedAt.atOffset(ZoneOffset.UTC))
                .param("id", candidateId)
                .param("userId", userId)
                .update();
    }

    private DiscoveryCandidate mapRow(ResultSet rs, int rowNum) throws SQLException {
        Map<String, Object> raw = json.readValue(rs.getString("fields"), MAP);
        Map<String, String> fields = new LinkedHashMap<>();
        for (String name : DiscoveryFields.ALL) {
            if (raw.get(name) instanceof String value) {
                fields.put(name, value);
            }
        }
        Map<String, String> quotes = new LinkedHashMap<>();
        if (raw.get(QUOTES_KEY) instanceof Map<?, ?> q) {
            // JSONB does not keep key order, so rebuild it in DiscoveryFields.ALL order.
            for (String name : DiscoveryFields.ALL) {
                if (q.get(name) instanceof String quote) {
                    quotes.put(name, quote);
                }
            }
        }
        return new DiscoveryCandidate(
                rs.getObject("id", UUID.class),
                rs.getObject("user_id", UUID.class),
                rs.getObject("evidence_id", UUID.class),
                fields,
                quotes,
                json.readValue(rs.getString("unknown"), LIST),
                rs.getString("quality"),
                rs.getString("review_status"),
                rs.getObject("subscription_id", UUID.class),
                rs.getObject("created_at", OffsetDateTime.class).toInstant());
    }
}
