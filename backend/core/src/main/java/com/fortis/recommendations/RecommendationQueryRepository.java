package com.fortis.recommendations;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** STEP C — The read side of recommendations. */
@Repository
public class RecommendationQueryRepository {

    private static final TypeReference<List<String>> STRINGS = new TypeReference<>() {
    };

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public RecommendationQueryRepository(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public List<RecommendationView> findPresented(UUID userId) {
        return jdbc.sql("""
                        SELECT r.id, r.subscription_id, m.normalized_name AS merchant, r.action, r.explanation,
                               r.reason_codes::text AS reason_codes, r.requires_user_approval, r.model_version,
                               r.created_at,
                               ARRAY(SELECT rs.evidence_id FROM recommendation_sources rs
                                      WHERE rs.user_id=r.user_id AND rs.recommendation_id=r.id
                                        AND rs.evidence_id IS NOT NULL ORDER BY rs.evidence_id) AS evidence_ids,
                               ARRAY(SELECT rs.research_finding_id FROM recommendation_sources rs
                                      WHERE rs.user_id=r.user_id AND rs.recommendation_id=r.id
                                        AND rs.research_finding_id IS NOT NULL ORDER BY rs.research_finding_id) AS research_finding_ids
                          FROM recommendations r
                          JOIN subscriptions s ON s.user_id = r.user_id AND s.id = r.subscription_id
                          JOIN merchants m ON m.id = s.merchant_id
                         WHERE r.user_id = :userId AND r.status = 'PRESENTED'
                         ORDER BY r.created_at DESC, r.id
                        """)
                .param("userId", userId)
                .query(this::mapRow)
                .list();
    }

    /** Already done: one row -> RecommendationView. */
    RecommendationView mapRow(ResultSet rs, int rowNum) throws SQLException {
        return new RecommendationView(
                rs.getObject("id", UUID.class),
                rs.getObject("subscription_id", UUID.class),
                rs.getString("merchant"),
                rs.getString("action"),
                rs.getString("explanation"),
                json.readValue(rs.getString("reason_codes"), STRINGS),
                uuids(rs.getArray("evidence_ids")),
                uuids(rs.getArray("research_finding_ids")),
                rs.getBoolean("requires_user_approval"),
                rs.getString("model_version") == null ? "TEMPLATE" : "MODEL",
                rs.getObject("created_at", OffsetDateTime.class).toInstant());
    }

    private static List<UUID> uuids(java.sql.Array sqlArray) throws SQLException {
        if (sqlArray == null) {
            return List.of();
        }
        try {
            Object value = sqlArray.getArray();
            if (!(value instanceof Object[] ids)) {
                throw new SQLException("Expected a PostgreSQL UUID array");
            }
            return java.util.Arrays.stream(ids)
                    .map(id -> id instanceof UUID uuid ? uuid : UUID.fromString(id.toString()))
                    .toList();
        } finally {
            sqlArray.free();
        }
    }
}
