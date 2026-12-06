package com.fortis.notifications;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class PushTokenRepository {

    private final JdbcClient jdbc;

    public PushTokenRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void register(UUID userId, String platform, String token, Instant now) {
        int changed = jdbc.sql("""
                        INSERT INTO notification_push_tokens (user_id, platform, expo_push_token, created_at, updated_at)
                        VALUES (:userId, :platform, :token, :now, :now)
                        ON CONFLICT (expo_push_token) DO UPDATE
                           SET user_id = EXCLUDED.user_id,
                               platform = EXCLUDED.platform,
                               updated_at = EXCLUDED.updated_at,
                               revoked_at = NULL
                         WHERE notification_push_tokens.user_id = EXCLUDED.user_id
                            OR notification_push_tokens.revoked_at IS NOT NULL
                        """)
                .param("userId", userId)
                .param("platform", platform)
                .param("token", token)
                .param("now", now.atOffset(ZoneOffset.UTC))
                .update();
        if (changed != 1) {
            throw new PushTokenOwnershipConflictException();
        }
    }

    public void revokeAll(UUID userId, Instant now) {
        jdbc.sql("""
                        UPDATE notification_push_tokens SET revoked_at = :now, updated_at = :now
                         WHERE user_id = :userId AND revoked_at IS NULL
                        """)
                .param("now", now.atOffset(ZoneOffset.UTC))
                .param("userId", userId)
                .update();
    }

    public boolean hasActive(UUID userId) {
        return jdbc.sql("""
                        SELECT EXISTS (SELECT 1 FROM notification_push_tokens
                                        WHERE user_id = :userId AND revoked_at IS NULL)
                        """)
                .param("userId", userId)
                .query(Boolean.class)
                .single();
    }
}
