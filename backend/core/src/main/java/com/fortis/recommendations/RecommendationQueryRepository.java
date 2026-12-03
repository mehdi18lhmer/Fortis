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

    /**
     * TODO (you) — STEP C2: the suggestions the app may show this user.
     *
     * Write ONE SQL query with jdbc.sql("""…""") that returns, for :userId only:
     *   - only rows with status = 'PRESENTED'  (DRAFT = not approved for users, EXPIRED = replaced,
     *     DISMISSED/ACCEPTED = already answered);
     *   - the merchant name: JOIN subscriptions s ON s.user_id = r.user_id AND s.id = r.subscription_id,
     *     then JOIN merchants m ON m.id = s.merchant_id  (select m.normalized_name AS merchant);
     *   - columns: r.id, r.subscription_id, merchant, r.action, r.explanation,
     *     r.reason_codes::text AS reason_codes, r.requires_user_approval, r.model_version, r.created_at;
     *   - newest first: ORDER BY r.created_at DESC, r.id
     * then .param("userId", userId).query(this::mapRow).list();
     *
     * The row mapper below is already written. Watch the JOIN on BOTH user_id and id: it keeps the
     * ownership rule even inside the join.
     *
     * Test it with: ./mvnw test -Dtest=RecommendationReadIntegrationTest
     */
    public List<RecommendationView> findPresented(UUID userId) {
        // Only this user's PRESENTED suggestions. The subscription join matches on user_id AND id,
        // so even the join can never reach another user's subscription.
        return jdbc.sql("""
                        SELECT r.id, r.subscription_id, m.normalized_name AS merchant, r.action, r.explanation,
                               r.reason_codes::text AS reason_codes, r.requires_user_approval, r.model_version,
                               r.created_at
                          FROM recommendations r
                          JOIN subscriptions s ON s.user_id = r.user_id AND s.id = r.subscription_id
                          JOIN merchants m ON m.id = s.merchant_id
                         WHERE r.user_id = :userId
                           AND r.status = 'PRESENTED'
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
                rs.getBoolean("requires_user_approval"),
                rs.getString("model_version") == null ? "TEMPLATE" : "MODEL",
                rs.getObject("created_at", OffsetDateTime.class).toInstant());
    }
}
