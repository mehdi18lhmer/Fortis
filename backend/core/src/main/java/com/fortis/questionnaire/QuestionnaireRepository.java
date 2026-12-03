package com.fortis.questionnaire;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * STEP B — questionnaire_responses (V3). Every save is a NEW row, so the history of answers is
 * kept; the newest row is the current one. A value assessment points to the exact row it used.
 */
@Repository
public class QuestionnaireRepository {

    private final JdbcClient jdbc;

    public QuestionnaireRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** A stored response (the answers + which row and version they are). */
    public record Stored(UUID id, UUID subscriptionId, String questionnaireVersion, QuestionnaireAnswers answers,
            Instant createdAt) {
    }

    /** @return the new row id */
    public UUID insert(UUID userId, UUID subscriptionId, QuestionnaireAnswers a, String version, Instant now) {
        return jdbc.sql("""
                        INSERT INTO questionnaire_responses (user_id, subscription_id, importance, satisfaction,
                                                             affordability, replaceability, purpose, notes,
                                                             questionnaire_version, created_at)
                        VALUES (:userId, :subscriptionId, :importance, :satisfaction,
                                :affordability, :replaceability, :purpose, :notes, :version, :now)
                        RETURNING id
                        """)
                .param("userId", userId)
                .param("subscriptionId", subscriptionId)
                .param("importance", a.importance())
                .param("satisfaction", a.satisfaction())
                .param("affordability", a.affordability())
                .param("replaceability", a.replaceability())
                .param("purpose", a.purpose())
                .param("notes", a.notes())
                .param("version", version)
                .param("now", now.atOffset(ZoneOffset.UTC))
                .query(UUID.class)
                .single();
    }

    /** The user's newest answers for this subscription, if any. Owner-scoped. */
    public Optional<Stored> latest(UUID userId, UUID subscriptionId) {
        return jdbc.sql("""
                        SELECT id, subscription_id, questionnaire_version, importance, satisfaction, affordability,
                               replaceability, purpose, notes, created_at
                          FROM questionnaire_responses
                         WHERE user_id = :userId AND subscription_id = :subscriptionId
                         ORDER BY created_at DESC, id DESC
                         LIMIT 1
                        """)
                .param("userId", userId)
                .param("subscriptionId", subscriptionId)
                .query((rs, n) -> new Stored(
                        rs.getObject("id", UUID.class),
                        rs.getObject("subscription_id", UUID.class),
                        rs.getString("questionnaire_version"),
                        new QuestionnaireAnswers(
                                rs.getObject("importance", Integer.class),
                                rs.getObject("satisfaction", Integer.class),
                                rs.getString("affordability"),
                                rs.getString("replaceability"),
                                rs.getString("purpose"),
                                rs.getString("notes")),
                        rs.getObject("created_at", java.time.OffsetDateTime.class).toInstant()))
                .optional();
    }
}
