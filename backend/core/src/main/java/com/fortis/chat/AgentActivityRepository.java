package com.fortis.chat;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * What Fortis's agents did lately for ONE user, for the chatbot tool get_agent_activity (ADR 0009).
 *
 * Reads the orchestrator's run record (workflow_runs, V13) and names what each run was about: the
 * provider of a price check, or the merchant the Discovery Agent proposed for a receipt. Nothing else:
 * no receipt text, no AI output, no other user's rows.
 */
@Repository
public class AgentActivityRepository {

    static final int LIMIT = 10;

    private final JdbcClient jdbc;

    public AgentActivityRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * @param about the provider (PRICE_CHECK, NEWS_CHECK) or proposed merchant (RECEIPT), else null
     */
    public record Run(String workflow, String trigger, String status, String currentStep, String outcome, String about,
            Instant startedAt, Instant finishedAt) {
    }

    /** The user's latest runs, newest first (at most {@link #LIMIT}). */
    public List<Run> recent(UUID userId) {
        return jdbc.sql("""
                        SELECT r.workflow, r.trigger, r.status, r.current_step, r.outcome, r.started_at, r.finished_at,
                               CASE r.workflow
                                 WHEN 'PRICE_CHECK' THEN (SELECT l.provider_name FROM research_lookups l WHERE l.id = r.subject_id)
                                 WHEN 'NEWS_CHECK' THEN (SELECT n.provider_name FROM news_checks n WHERE n.id = r.subject_id)
                                 WHEN 'RECEIPT' THEN (SELECT d.proposed_fields_json ->> 'merchant' FROM discovery_candidates d
                                                       WHERE d.user_id = r.user_id AND d.evidence_id = r.subject_id
                                                       ORDER BY d.created_at DESC LIMIT 1)
                               END AS about
                          FROM workflow_runs r
                         WHERE r.user_id = :userId
                         ORDER BY r.started_at DESC, r.id DESC
                         LIMIT :limit
                        """)
                .param("userId", userId)
                .param("limit", LIMIT)
                .query((rs, n) -> new Run(rs.getString("workflow"), rs.getString("trigger"), rs.getString("status"),
                        rs.getString("current_step"), rs.getString("outcome"), rs.getString("about"),
                        rs.getObject("started_at", OffsetDateTime.class).toInstant(),
                        rs.getObject("finished_at", OffsetDateTime.class) == null ? null
                                : rs.getObject("finished_at", OffsetDateTime.class).toInstant()))
                .list();
    }
}
