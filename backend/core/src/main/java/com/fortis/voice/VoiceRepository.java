package com.fortis.voice;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** The voice_calls table (V14, ADR 0010). It holds ids, a token hash, the language and times: no audio, no text. */
@Repository
public class VoiceRepository {

    private final JdbcClient jdbc;

    public VoiceRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** One call, as the Vapi endpoint needs it. */
    public record Call(UUID id, UUID userId, UUID chatSessionId, String vapiCallId, String language, Instant expiresAt) {
    }

    public UUID insert(UUID userId, byte[] tokenHash, UUID chatSessionId, String language, Instant now, Instant expiresAt) {
        return jdbc.sql("""
                        INSERT INTO voice_calls (user_id, token_hash, chat_session_id, language, created_at, expires_at)
                        VALUES (:u, :h, :s, :l, :now, :exp) RETURNING id""")
                .param("u", userId).param("h", tokenHash).param("s", chatSessionId).param("l", language)
                .param("now", now.atOffset(ZoneOffset.UTC)).param("exp", expiresAt.atOffset(ZoneOffset.UTC))
                .query(UUID.class).single();
    }

    /** Serialize call creation with the same user lock order as consent changes. */
    public void lockUser(UUID userId) {
        jdbc.sql("SELECT id FROM users WHERE id=:u FOR NO KEY UPDATE").param("u",userId).query(UUID.class).single();
    }

    /** How many calls the user started since then (the hourly limit). */
    public int callsSince(UUID userId, Instant since) {
        return jdbc.sql("SELECT count(*) FROM voice_calls WHERE user_id = :u AND created_at >= :since")
                .param("u", userId).param("since", since.atOffset(ZoneOffset.UTC))
                .query(Integer.class).single();
    }

    /** True if the conversation is this user's and has not expired. */
    public boolean ownsLiveChat(UUID userId, UUID chatSessionId, Instant now) {
        return jdbc.sql("""
                        SELECT EXISTS (SELECT 1 FROM chat_sessions
                                       WHERE user_id = :u AND id = :s
                                         AND (retention_until IS NULL OR retention_until > :now))""")
                .param("u", userId).param("s", chatSessionId).param("now", now.atOffset(ZoneOffset.UTC))
                .query(Boolean.class).single();
    }

    /** The call with this token hash, locked until the transaction ends (two questions at once wait in turn). */
    public Optional<Call> lockByTokenHash(byte[] tokenHash) {
        return jdbc.sql("""
                        SELECT id, user_id, chat_session_id, vapi_call_id, language, expires_at
                        FROM voice_calls WHERE token_hash = :h FOR UPDATE""")
                .param("h", tokenHash)
                .query((rs, n) -> new Call(rs.getObject("id", UUID.class), rs.getObject("user_id", UUID.class),
                        rs.getObject("chat_session_id", UUID.class), rs.getString("vapi_call_id"),
                        rs.getString("language"), rs.getTimestamp("expires_at").toInstant()))
                .optional();
    }

    /** Ties the call to Vapi's call id, on its first question. */
    public void bindVapiCall(UUID id, String vapiCallId) {
        jdbc.sql("UPDATE voice_calls SET vapi_call_id = :v WHERE id = :id AND vapi_call_id IS NULL")
                .param("v", vapiCallId).param("id", id).update();
    }

    /** After an answer: the conversation the next question continues, and one more question counted. */
    public void recordQuestion(UUID id, UUID userId, UUID chatSessionId) {
        jdbc.sql("""
                        UPDATE voice_calls SET questions = questions + 1,
                               chat_session_id = (SELECT s.id FROM chat_sessions s WHERE s.user_id = :u AND s.id = :s)
                        WHERE id = :id AND user_id = :u""")
                .param("id", id).param("u", userId).param("s", chatSessionId).update();
    }

    /** Deletes calls that expired before then. */
    public int deleteExpiredBefore(Instant before) {
        return jdbc.sql("DELETE FROM voice_calls WHERE expires_at < :before")
                .param("before", before.atOffset(ZoneOffset.UTC)).update();
    }
}
