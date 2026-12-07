package com.fortis.chat;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import tools.jackson.databind.json.JsonMapper;

/**
 * chat_sessions, chat_messages and the CHATBOT rows of agent_runs (V6, V7, V8). Every query is scoped
 * to ONE user: a session id from another user simply finds nothing.
 */
@Repository
public class ChatRepository {

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public ChatRepository(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /** A past message, as the model sees it. @param role USER or ASSISTANT */
    public record Turn(String role, String content) {
    }

    public record Stored(UUID id, Instant createdAt) {
    }

    public UUID createSession(UUID userId, Instant now, Instant retentionUntil) {
        return jdbc.sql("""
                        INSERT INTO chat_sessions (user_id, created_at, retention_until)
                        VALUES (:userId, :now, :until) RETURNING id
                        """)
                .param("userId", userId)
                .param("now", utc(now))
                .param("until", utc(retentionUntil))
                .query(UUID.class)
                .single();
    }

    /**
     * True if the session is this user's and not expired. Locks it until the transaction ends, so the
     * retention job cannot delete it while a message is being added.
     */
    public boolean lockSession(UUID userId, UUID sessionId, Instant now) {
        return jdbc.sql("""
                        SELECT id FROM chat_sessions
                         WHERE user_id = :userId AND id = :id
                           AND (retention_until IS NULL OR retention_until > :now)
                           FOR UPDATE
                        """)
                .param("userId", userId)
                .param("id", sessionId)
                .param("now", utc(now))
                .query(UUID.class)
                .optional()
                .isPresent();
    }

    /** How many questions this user asked since `since` (for the hourly limit). */
    public int questionsSince(UUID userId, Instant since) {
        return jdbc.sql("SELECT count(*) FROM chat_messages WHERE user_id = :userId AND role = 'USER' AND created_at > :since")
                .param("userId", userId)
                .param("since", utc(since))
                .query(Integer.class)
                .single();
    }

    public Stored insertMessage(UUID userId, UUID sessionId, String role, String content, List<String> toolNames,
            UUID agentRunId, Instant createdAt) {
        return jdbc.sql("""
                        INSERT INTO chat_messages (user_id, session_id, role, content, tool_names_json, agent_run_id,
                                                   created_at)
                        VALUES (:userId, :sessionId, :role, :content, CAST(:tools AS jsonb), :runId, :createdAt)
                        RETURNING id, created_at
                        """)
                .param("userId", userId)
                .param("sessionId", sessionId)
                .param("role", role)
                .param("content", content)
                .param("tools", json.writeValueAsString(toolNames))
                .param("runId", agentRunId)
                .param("createdAt", utc(createdAt))
                .query((rs, n) -> new Stored(rs.getObject("id", UUID.class),
                        rs.getObject("created_at", OffsetDateTime.class).toInstant()))
                .single();
    }

    /** The last `limit` questions and answers of the session, oldest first. */
    public List<Turn> recentTurns(UUID userId, UUID sessionId, int limit) {
        List<Turn> newestFirst = jdbc.sql("""
                        SELECT role, content FROM chat_messages
                         WHERE user_id = :userId AND session_id = :sessionId
                           AND role IN ('USER', 'ASSISTANT') AND content IS NOT NULL
                         ORDER BY created_at DESC, id DESC
                         LIMIT :limit
                        """)
                .param("userId", userId)
                .param("sessionId", sessionId)
                .param("limit", limit)
                .query((rs, n) -> new Turn(rs.getString("role"), rs.getString("content")))
                .list();
        List<Turn> turns = new ArrayList<>(newestFirst);
        Collections.reverse(turns);
        return turns;
    }

    public void touchSession(UUID userId, UUID sessionId, Instant now, Instant retentionUntil) {
        jdbc.sql("""
                        UPDATE chat_sessions SET last_message_at = :now, retention_until = :until
                         WHERE user_id = :userId AND id = :id
                        """)
                .param("now", utc(now))
                .param("until", utc(retentionUntil))
                .param("userId", userId)
                .param("id", sessionId)
                .update();
    }

    /**
     * The audit row of one answer (§3.5 "persist model, prompt, tool and policy versions"). It holds
     * references and versions only, never the question or the answer (those live in chat_messages and
     * are deleted with the session).
     *
     * @param status SUCCEEDED, FALLBACK_USED, REJECTED_BY_VALIDATOR or TIMED_OUT
     */
    public UUID insertRun(UUID userId, String requestId, ChatStepResponse.Agent agent, String status,
            List<String> toolNames, int latencyMs, UUID questionId) {
        return jdbc.sql("""
                        INSERT INTO agent_runs (user_id, agent_role, request_id, model_id, prompt_version,
                                                agent_version, tool_names_json, status, latency_ms, input_ref)
                        VALUES (:userId, 'CHATBOT', :requestId, :modelId, :promptVersion, :agentVersion,
                                CAST(:tools AS jsonb), :status, :latencyMs, :inputRef)
                        RETURNING id
                        """)
                .param("userId", userId)
                .param("requestId", requestId)
                .param("modelId", orUnreported(agent == null ? null : agent.modelId()))
                .param("promptVersion", orUnreported(agent == null ? null : agent.promptVersion()))
                .param("agentVersion", orUnreported(agent == null ? null : agent.agentVersion()))
                .param("tools", json.writeValueAsString(toolNames))
                .param("status", status)
                .param("latencyMs", Math.max(0, latencyMs))
                .param("inputRef", "chat_message:" + questionId)
                .query(UUID.class)
                .single();
    }

    /** A conversation the app shows again. @param retentionUntil when it will be deleted */
    public record Session(UUID id, Instant retentionUntil) {
    }

    /** A stored question or answer, as the app shows it. @param fallback the answer was Fortis's fixed fallback */
    public record Shown(UUID id, String role, String content, List<String> toolNames, boolean fallback, Instant createdAt) {
    }

    /** The user's most recent conversation that has not expired, if any. */
    public java.util.Optional<Session> latestSession(UUID userId, Instant now) {
        return jdbc.sql("""
                        SELECT id, retention_until FROM chat_sessions
                         WHERE user_id = :userId AND (retention_until IS NULL OR retention_until > :now)
                         ORDER BY COALESCE(last_message_at, created_at) DESC, id DESC
                         LIMIT 1
                        """)
                .param("userId", userId)
                .param("now", utc(now))
                .query((rs, n) -> new Session(rs.getObject("id", UUID.class),
                        rs.getObject("retention_until", OffsetDateTime.class) == null ? null
                                : rs.getObject("retention_until", OffsetDateTime.class).toInstant()))
                .optional();
    }

    /** The last `limit` questions and answers of the session, oldest first, with each answer's fallback flag. */
    public List<Shown> shownMessages(UUID userId, UUID sessionId, int limit) {
        List<Shown> newestFirst = jdbc.sql("""
                        SELECT m.id, m.role, m.content, m.tool_names_json::text AS tools, m.created_at,
                               (m.role = 'ASSISTANT' AND COALESCE(r.status, 'FALLBACK_USED') <> 'SUCCEEDED') AS fallback
                          FROM chat_messages m
                          LEFT JOIN agent_runs r ON r.id = m.agent_run_id
                         WHERE m.user_id = :userId AND m.session_id = :sessionId
                           AND m.role IN ('USER', 'ASSISTANT') AND m.content IS NOT NULL
                         ORDER BY m.created_at DESC, m.id DESC
                         LIMIT :limit
                        """)
                .param("userId", userId)
                .param("sessionId", sessionId)
                .param("limit", limit)
                .query((rs, n) -> new Shown(rs.getObject("id", UUID.class), rs.getString("role"), rs.getString("content"),
                        List.of(json.readValue(rs.getString("tools"), String[].class)), rs.getBoolean("fallback"),
                        rs.getObject("created_at", OffsetDateTime.class).toInstant()))
                .list();
        List<Shown> shown = new ArrayList<>(newestFirst);
        Collections.reverse(shown);
        return shown;
    }

    /** Deletes one of the user's conversations and its messages. @return false if it is not this user's */
    public boolean deleteSession(UUID userId, UUID sessionId) {
        return jdbc.sql("DELETE FROM chat_sessions WHERE user_id = :userId AND id = :id")
                .param("userId", userId)
                .param("id", sessionId)
                .update() > 0;
    }

    /** Deletes expired conversations; their messages go with them (ON DELETE CASCADE). */
    public int deleteExpired(Instant now) {
        return jdbc.sql("DELETE FROM chat_sessions WHERE retention_until IS NOT NULL AND retention_until <= :now")
                .param("now", utc(now))
                .update();
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }

    private static String orUnreported(String value) {
        return value == null || value.isBlank() ? "unreported" : value;
    }
}
