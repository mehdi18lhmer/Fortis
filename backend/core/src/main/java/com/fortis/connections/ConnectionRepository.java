package com.fortis.connections;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import tools.jackson.databind.json.JsonMapper;

/** Storage for email connections, pending provider sign-ins (oauth_states) and scan runs. */
@Repository
public class ConnectionRepository {

    public static final String GMAIL = "GMAIL";
    public static final String OUTLOOK = "OUTLOOK";

    /** A pending provider sign-in, taken once. */
    public record PendingSignIn(UUID userId, String provider, String codeVerifier, String nonce, String returnUri) {
    }

    /** A connection with what the backend needs internally (never sent to the app). */
    public record Stored(UUID id, UUID userId, String provider, String status, String tokenRef, boolean live) {
    }

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public ConnectionRepository(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    // ---- pending sign-ins -------------------------------------------------------------------------

    public void savePendingSignIn(String provider, String stateSha256, UUID userId, String codeVerifier, String nonce,
            String returnUri, Instant expiresAt, Instant now) {
        jdbc.sql("DELETE FROM oauth_states WHERE expires_at <= :now").param("now", ts(now)).update();
        jdbc.sql("""
                        INSERT INTO oauth_states (state_sha256, user_id, provider, code_verifier, oidc_nonce, return_uri, expires_at, created_at)
                        VALUES (:s, :u, :p, :v, :nonce, :r, :e, :now)""")
                .param("s", stateSha256).param("u", userId).param("p", provider).param("v", codeVerifier)
                .param("nonce", nonce).param("r", returnUri)
                .param("e", ts(expiresAt)).param("now", ts(now)).update();
    }

    /** Takes (deletes) the pending sign-in: a state works once, and only before it expires. */
    public Optional<PendingSignIn> takePendingSignIn(String stateSha256, String provider, Instant now) {
        return jdbc.sql("""
                        DELETE FROM oauth_states WHERE state_sha256 = :s AND provider = :p
                        RETURNING user_id, provider, code_verifier, oidc_nonce, return_uri, expires_at""")
                .param("s", stateSha256)
                .param("p", provider)
                .query((rs, n) -> rs.getTimestamp("expires_at").toInstant().isAfter(now)
                        ? new PendingSignIn(rs.getObject("user_id", UUID.class), rs.getString("provider"),
                                rs.getString("code_verifier"), rs.getString("oidc_nonce"), rs.getString("return_uri"))
                        : null)
                .optional();
    }

    // ---- connections ------------------------------------------------------------------------------

    /** Live (not revoked) connections of this provider, locked until the transaction ends. */
    public List<Stored> liveForUpdate(UUID userId, String provider) {
        return jdbc.sql("""
                        SELECT id, user_id, provider, status, encrypted_token_ref, revoked_at IS NULL AS live FROM connections
                         WHERE user_id = :u AND provider = :p AND revoked_at IS NULL FOR UPDATE""")
                .param("u", userId).param("p", provider).query(ConnectionRepository::stored).list();
    }

    public Optional<Stored> find(UUID userId, UUID id) {
        return jdbc.sql("""
                        SELECT id, user_id, provider, status, encrypted_token_ref, revoked_at IS NULL AS live
                          FROM connections WHERE user_id = :u AND id = :id""")
                .param("u", userId).param("id", id).query(ConnectionRepository::stored).optional();
    }

    public Optional<Stored> findLive(UUID userId, String provider) {
        return jdbc.sql("""
                        SELECT id, user_id, provider, status, encrypted_token_ref, revoked_at IS NULL AS live FROM connections
                         WHERE user_id = :u AND provider = :p AND revoked_at IS NULL""")
                .param("u", userId).param("p", provider).query(ConnectionRepository::stored).optional();
    }

    public Optional<Stored> findByProviderAccount(UUID userId, String provider, String account) {
        return jdbc.sql("""
                        SELECT id, user_id, provider, status, encrypted_token_ref, revoked_at IS NULL AS live
                          FROM connections
                         WHERE user_id = :u AND provider = :p AND provider_account_id = :a
                         ORDER BY created_at DESC LIMIT 1 FOR UPDATE
                        """)
                .param("u", userId).param("p", provider).param("a", account)
                .query(ConnectionRepository::stored).optional();
    }

    public UUID insertActive(UUID userId, String provider, String accountId, String accountLabel, List<String> scopes,
            String tokenRef, Instant now) {
        return jdbc.sql("""
                        INSERT INTO connections (user_id, provider, provider_account_id, provider_account_label, status,
                                                 scopes, encrypted_token_ref, created_at, consent_id)
                        VALUES (:u, :p, :a, :label, 'ACTIVE', CAST(:s AS jsonb), :t, :now, (SELECT id FROM consents WHERE user_id=:u AND source_type='EMAIL_RECEIPT' AND purpose='DISCOVERY' AND revoked_at IS NULL AND COALESCE(scope_json->>'provider','GMAIL')=:p LIMIT 1)) RETURNING id""")
                .param("u", userId).param("p", provider).param("a", accountId).param("label", accountLabel)
                .param("s", json.writeValueAsString(scopes))
                .param("t", tokenRef).param("now", ts(now)).query(UUID.class).single();
    }

    public void activate(UUID userId, UUID id, String accountId, String accountLabel, List<String> scopes, String tokenRef) {
        jdbc.sql("""
                        UPDATE connections
                           SET provider_account_id = :a, provider_account_label = :label, status = 'ACTIVE',
                               scopes = CAST(:s AS jsonb),
                               encrypted_token_ref = :t, revoked_at = NULL, sync_cursor = NULL, last_sync_at = NULL,
                               consent_id=(SELECT co.id FROM consents co WHERE co.user_id=:u AND co.source_type='EMAIL_RECEIPT' AND co.purpose='DISCOVERY' AND co.revoked_at IS NULL AND COALESCE(co.scope_json->>'provider','GMAIL')=connections.provider LIMIT 1)
                         WHERE user_id = :u AND id = :id
                        """)
                .param("u", userId).param("id", id).param("a", accountId).param("label", accountLabel)
                .param("s", json.writeValueAsString(scopes))
                .param("t", tokenRef).update();
    }

    public boolean replaceTokenRef(UUID userId, UUID id, String oldRef, String newRef) {
        return jdbc.sql("""
                        UPDATE connections SET encrypted_token_ref = :newRef
                         WHERE user_id = :u AND id = :id AND encrypted_token_ref = :oldRef AND revoked_at IS NULL
                        """)
                .param("u", userId).param("id", id).param("oldRef", oldRef).param("newRef", newRef).update() == 1;
    }

    /** REVOKED, the token reference removed. Repeat = no change. */
    public void markRevoked(UUID userId, UUID id, Instant now) {
        jdbc.sql("""
                        UPDATE connections SET status = 'REVOKED', revoked_at = COALESCE(revoked_at, :now),
                               encrypted_token_ref = NULL, sync_cursor = NULL
                         WHERE user_id = :u AND id = :id""")
                .param("u", userId).param("id", id).param("now", ts(now)).update();
    }

    /** Google refused the stored access: the user must reconnect (the token is gone). */
    public void markError(UUID userId, UUID id) {
        jdbc.sql("UPDATE connections SET status = 'ERROR' WHERE user_id = :u AND id = :id AND revoked_at IS NULL")
                .param("u", userId).param("id", id).update();
    }

    public void markSynced(UUID userId, UUID id, Instant now, String cursor) {
        jdbc.sql("""
                        UPDATE connections SET last_sync_at = :now, sync_cursor = COALESCE(:c, sync_cursor)
                         WHERE user_id = :u AND id = :id""")
                .param("u", userId).param("id", id).param("now", ts(now)).param("c", cursor).update();
    }

    public List<ConnectionView> list(UUID userId) {
        return jdbc.sql("""
                        SELECT c.id, c.provider, COALESCE(c.provider_account_label, c.provider_account_id) AS provider_account_id,
                               c.status, c.scopes::text AS scopes, c.created_at,
                               c.last_sync_at, c.revoked_at,
                               r.status AS scan_status, r.messages_seen, r.started_at, r.completed_at, r.error_code,
                               (SELECT count(*) FROM email_message_refs m WHERE m.user_id = c.user_id
                                   AND m.scan_run_id = r.id AND m.evidence_id IS NOT NULL) AS receipts
                          FROM connections c
                          LEFT JOIN LATERAL (SELECT * FROM email_scan_runs s WHERE s.user_id = c.user_id AND s.connection_id = c.id
                                              ORDER BY s.started_at DESC LIMIT 1) r ON true
                         WHERE c.user_id = :u
                         ORDER BY c.revoked_at IS NOT NULL, c.created_at DESC""")
                .param("u", userId)
                .query((rs, n) -> new ConnectionView(rs.getObject("id", UUID.class), rs.getString("provider"),
                        rs.getString("provider_account_id"), rs.getString("status"),
                        List.of(json.readValue(rs.getString("scopes"), String[].class)),
                        instant(rs, "created_at"), instant(rs, "last_sync_at"), instant(rs, "revoked_at"),
                        rs.getString("scan_status") == null ? null
                                : new ConnectionView.LastScan(rs.getString("scan_status"), rs.getInt("messages_seen"),
                                        rs.getInt("receipts"), instant(rs, "started_at"), instant(rs, "completed_at"),
                                        rs.getString("error_code"))))
                .list();
    }

    // ---- scan runs --------------------------------------------------------------------------------

    public UUID startScan(UUID userId, UUID connectionId, String trigger, Instant now) {
        return jdbc.sql("""
                        INSERT INTO email_scan_runs (user_id, connection_id, trigger, status, started_at, consent_id)
                        VALUES (:u, :c, :t, 'RUNNING', :now, (SELECT consent_id FROM connections WHERE user_id=:u AND id=:c)) RETURNING id""")
                .param("u", userId).param("c", connectionId).param("t", trigger).param("now", ts(now)).query(UUID.class).single();
    }

    public void finishScan(UUID userId, UUID runId, String status, int messagesSeen, String cursorAfter, String errorCode, Instant now) {
        jdbc.sql("""
                        UPDATE email_scan_runs SET status = :s, messages_seen = :m, cursor_after = :c, error_code = :e,
                               completed_at = :now
                         WHERE user_id = :u AND id = :id""")
                .param("s", status).param("m", messagesSeen).param("c", cursorAfter).param("e", errorCode)
                .param("now", ts(now)).param("u", userId).param("id", runId).update();
    }

    private static Stored stored(ResultSet rs, int n) throws SQLException {
        return new Stored(rs.getObject("id", UUID.class), rs.getObject("user_id", UUID.class), rs.getString("provider"),
                rs.getString("status"), rs.getString("encrypted_token_ref"), rs.getBoolean("live"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp t = rs.getTimestamp(column);
        return t == null ? null : t.toInstant();
    }

    private static Timestamp ts(Instant instant) {
        return Timestamp.from(instant);
    }
}
