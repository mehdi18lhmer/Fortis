package com.fortis.recommendations;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** recommendation_feedback (V4). Every save is a NEW row: the user may change their mind; history is kept. */
@Repository
public class FeedbackRepository {

    private final JdbcClient jdbc;

    public FeedbackRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * True if this recommendation is the user's AND was shown to them (any status except DRAFT).
     * FOR KEY SHARE keeps the row from being deleted until the feedback is saved.
     */
    public boolean isVisibleToUser(UUID userId, UUID recommendationId) {
        return jdbc.sql("""
                        SELECT id FROM recommendations
                         WHERE user_id = :userId AND id = :id AND status <> 'DRAFT'
                           FOR KEY SHARE
                        """)
                .param("userId", userId)
                .param("id", recommendationId)
                .query(UUID.class)
                .optional()
                .isPresent();
    }

    public FeedbackView insert(UUID userId, UUID recommendationId, FeedbackRequest f, Instant now) {
        return jdbc.sql("""
                        INSERT INTO recommendation_feedback (user_id, recommendation_id, helpfulness,
                                                             corrected_value_level, user_reported_action,
                                                             comments, created_at)
                        VALUES (:userId, :recommendationId, :helpfulness, :level, :action, :comments, :now)
                        RETURNING id, recommendation_id, helpfulness, corrected_value_level,
                                  user_reported_action, comments, created_at
                        """)
                .param("userId", userId)
                .param("recommendationId", recommendationId)
                .param("helpfulness", f.helpfulness())
                .param("level", f.correctedValueLevel())
                .param("action", f.userReportedAction())
                .param("comments", f.comments() == null || f.comments().isBlank() ? null : f.comments().strip())
                .param("now", now.atOffset(ZoneOffset.UTC))
                .query((rs, n) -> new FeedbackView(
                        rs.getObject("id", UUID.class),
                        rs.getObject("recommendation_id", UUID.class),
                        rs.getObject("helpfulness", Integer.class),
                        rs.getString("corrected_value_level"),
                        rs.getString("user_reported_action"),
                        rs.getString("comments"),
                        rs.getObject("created_at", OffsetDateTime.class).toInstant()))
                .single();
    }
}
