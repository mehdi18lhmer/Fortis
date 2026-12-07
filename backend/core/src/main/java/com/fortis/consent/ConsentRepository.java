package com.fortis.consent;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * The consents table (V1 + V10). Every query is scoped to ONE user: the user id is always a
 * parameter, so a consent id from another user simply finds nothing.
 */
@Repository
public class ConsentRepository {

    private static final TypeReference<Map<String, Object>> OBJECT = new TypeReference<>() {
    };

    private static final String COLUMNS =
            "id, source_type, purpose, scope_json::text AS scope, policy_version, granted_at, revoked_at";

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public ConsentRepository(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /**
     * Locks the user's row until the transaction ends, so this user's consent changes run one after
     * the other (two taps on "Allow" cannot both create a consent). Other users are not blocked.
     */
    public void lockUser(UUID userId) {
        jdbc.sql("SELECT id FROM users WHERE id = :userId FOR NO KEY UPDATE")
                .param("userId", userId)
                .query(UUID.class)
                .single();
    }

    /** The active consent for this source, purpose and provider scope, if any. */
    public Optional<ConsentView> findActive(UUID userId, String sourceType, String purpose, String provider) {
        return jdbc.sql("SELECT " + COLUMNS + """
                         FROM consents
                        WHERE user_id = :userId AND source_type = :source AND purpose = :purpose
                          AND COALESCE(scope_json->>'provider', '') = COALESCE(:provider, '')
                          AND revoked_at IS NULL
                        """)
                .param("userId", userId)
                .param("source", sourceType)
                .param("purpose", purpose)
                .param("provider", provider)
                .query(this::mapRow)
                .optional();
    }

    /**
     * True if the user has an active consent for this source and purpose. FOR SHARE: inside a
     * transaction the row stays locked until it ends, so a concurrent revoke (an UPDATE) waits.
     */
    public boolean lockActive(UUID userId, String sourceType, String purpose) {
        return jdbc.sql("""
                        SELECT id FROM consents
                         WHERE user_id = :userId AND source_type = :source AND purpose = :purpose
                           AND revoked_at IS NULL
                           FOR SHARE
                        """)
                .param("userId", userId)
                .param("source", sourceType)
                .param("purpose", purpose)
                .query(UUID.class)
                .optional()
                .isPresent();
    }

    /** Provider-scoped consent check; the row remains locked through the enclosing transaction. */
    public boolean lockActiveForProvider(UUID userId, String sourceType, String purpose, String provider) {
        return jdbc.sql("""
                        SELECT id FROM consents
                         WHERE user_id = :userId AND source_type = :source AND purpose = :purpose
                           AND scope_json->>'provider' = :provider AND revoked_at IS NULL
                           FOR SHARE
                        """)
                .param("userId", userId)
                .param("source", sourceType)
                .param("purpose", purpose)
                .param("provider", provider)
                .query(UUID.class)
                .optional()
                .isPresent();
    }

    /**
     * True if the consent has exactly this scope and policy version. Compared as jsonb in
     * PostgreSQL, so key order and spacing do not matter ({"a":1,"b":2} = {"b":2, "a":1}).
     */
    public boolean hasSameTerms(UUID userId, UUID consentId, String scopeJson, String policyVersion) {
        return jdbc.sql("""
                        SELECT scope_json = CAST(:scope AS jsonb) AND policy_version = :policyVersion
                          FROM consents
                         WHERE user_id = :userId AND id = :id
                        """)
                .param("scope", scopeJson)
                .param("policyVersion", policyVersion)
                .param("userId", userId)
                .param("id", consentId)
                .query(Boolean.class)
                .single();
    }

    /** Stores a new ACTIVE consent and returns it. */
    public ConsentView insert(UUID userId, String sourceType, String purpose, String scopeJson, String policyVersion,
            Instant grantedAt) {
        return jdbc.sql("""
                        INSERT INTO consents (user_id, source_type, purpose, scope_json, policy_version, granted_at)
                        VALUES (:userId, :source, :purpose, CAST(:scope AS jsonb), :policyVersion, :grantedAt)
                        RETURNING\s""" + COLUMNS)
                .param("userId", userId)
                .param("source", sourceType)
                .param("purpose", purpose)
                .param("scope", scopeJson)
                .param("policyVersion", policyVersion)
                .param("grantedAt", grantedAt.atOffset(ZoneOffset.UTC))
                .query(this::mapRow)
                .single();
    }

    /**
     * Revokes the consent if it is this user's and still active. The row is KEPT (history).
     *
     * GREATEST(...): revoked_at is never before granted_at (the CHECK consents_revoked_after_granted).
     * Clocks can disagree by a few milliseconds (this server vs. PostgreSQL's now() in a seed, or two
     * app servers), and a revoke must never fail because of that.
     *
     * @return true if it was revoked now, false if it is not this user's or was already revoked
     */
    public boolean revoke(UUID userId, UUID consentId, Instant revokedAt) {
        return jdbc.sql("""
                        UPDATE consents SET revoked_at = GREATEST(CAST(:revokedAt AS timestamptz), granted_at)
                         WHERE user_id = :userId AND id = :id AND revoked_at IS NULL
                        """)
                .param("revokedAt", revokedAt.atOffset(ZoneOffset.UTC))
                .param("userId", userId)
                .param("id", consentId)
                .update() == 1;
    }

    /** True if this consent exists FOR THIS USER (active or revoked). */
    public boolean exists(UUID userId, UUID consentId) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM consents WHERE user_id = :userId AND id = :id)")
                .param("userId", userId)
                .param("id", consentId)
                .query(Boolean.class)
                .single();
    }

    /** The user's consents, active and revoked, newest first. */
    public List<ConsentView> list(UUID userId) {
        return jdbc.sql("SELECT " + COLUMNS + """
                         FROM consents
                        WHERE user_id = :userId
                        ORDER BY granted_at DESC, id
                        """)
                .param("userId", userId)
                .query(this::mapRow)
                .list();
    }

    private ConsentView mapRow(ResultSet rs, int rowNum) throws SQLException {
        OffsetDateTime revokedAt = rs.getObject("revoked_at", OffsetDateTime.class);
        return new ConsentView(
                rs.getObject("id", UUID.class),
                rs.getString("source_type"),
                rs.getString("purpose"),
                json.readValue(rs.getString("scope"), OBJECT),
                rs.getString("policy_version"),
                rs.getObject("granted_at", OffsetDateTime.class).toInstant(),
                revokedAt == null ? null : revokedAt.toInstant(),
                revokedAt == null);
    }
}
