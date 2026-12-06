package com.fortis.reminders;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import com.fortis.analysis.AnalysisRunRequest;

/**
 * STEP A — The reminders table (database/migrations V6; ARCHITECTURE.md §6.4, §8.3).
 *
 * A reminder's IDENTITY is (user, subscription, kind, target_date, lead_days) — the database
 * constraint reminders_identity_unique. "Remind me 1 day before the 21 Dec Canva renewal" can
 * exist only once, even if the analysis runs twice at the same moment.
 *
 * Names differ between the database and the Monitoring Engine; the mapping is in ONE place here:
 *   kind   RENEWAL <-> RENEWAL_UPCOMING,  TRIAL_END <-> TRIAL_ENDING
 *   state  QUEUED  <-> QUEUED,            SENT      <-> DELIVERED
 */
@Repository
public class ReminderRepository {

    private final JdbcClient jdbc;

    public ReminderRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Monitoring Engine kind -> database kind. */
    public static String dbKind(String engineKind) {
        return switch (engineKind) {
            case "RENEWAL_UPCOMING" -> "RENEWAL";
            case "TRIAL_ENDING" -> "TRIAL_END";
            default -> throw new IllegalArgumentException("Unknown reminder kind");
        };
    }

    private static String engineKind(String dbKind) {
        return "TRIAL_END".equals(dbKind) ? "TRIAL_ENDING" : "RENEWAL_UPCOMING";
    }

    /**
     * The user's reminders that are queued or already sent: the engine's "history", so it never
     * plans the same reminder twice. Only THIS user's rows (the engine cannot check ownership).
     * PRICE_CHANGE reminders are not the engine's business and are left out.
     */
    public List<AnalysisRunRequest.History> history(UUID userId) {
        return jdbc.sql("""
                        SELECT subscription_id, kind, target_date, lead_days, state
                          FROM reminders
                         WHERE user_id = :userId
                           AND state IN ('QUEUED', 'SENT')
                           AND kind IN ('RENEWAL', 'TRIAL_END')
                           AND lead_days <= 60
                         ORDER BY target_date, subscription_id, lead_days
                        """)
                .param("userId", userId)
                .query((rs, n) -> new AnalysisRunRequest.History(
                        rs.getObject("subscription_id", UUID.class).toString(),
                        engineKind(rs.getString("kind")),
                        rs.getObject("target_date", LocalDate.class),
                        rs.getInt("lead_days"),
                        "SENT".equals(rs.getString("state")) ? "DELIVERED" : "QUEUED"))
                .list();
    }

    /**
     * Inserts a QUEUED reminder unless one with the same identity exists.
     *
     * @return the new reminder's id, or empty if it already existed (nothing was inserted)
     */
    public Optional<UUID> insertIfAbsent(UUID userId, UUID subscriptionId, String dbKind, LocalDate targetDate,
            int leadDays, Instant dueAt) {
        return jdbc.sql("""
                        INSERT INTO reminders (user_id, subscription_id, kind, target_date, lead_days, due_at, state)
                        VALUES (:userId, :subscriptionId, :kind, :targetDate, :leadDays, :dueAt, 'QUEUED')
                        ON CONFLICT ON CONSTRAINT reminders_identity_unique DO NOTHING
                        RETURNING id
                        """)
                .param("userId", userId)
                .param("subscriptionId", subscriptionId)
                .param("kind", dbKind)
                .param("targetDate", targetDate)
                .param("leadDays", leadDays)
                .param("dueAt", dueAt.atOffset(ZoneOffset.UTC))
                .query(UUID.class)
                .optional();
    }

    /** Remembers which outbox event will deliver this reminder. */
    public void linkOutboxEvent(UUID userId, UUID reminderId, UUID outboxEventId) {
        jdbc.sql("UPDATE reminders SET outbox_event_id = :eventId WHERE id = :id AND user_id = :userId")
                .param("eventId", outboxEventId)
                .param("id", reminderId)
                .param("userId", userId)
                .update();
    }

    /**
     * Cancels a QUEUED reminder the engine says is no longer right (date changed, date passed, …).
     * A SENT reminder is never touched: it cannot be recalled (§8.3, Monitoring Engine docs).
     *
     * @return true if a row was cancelled
     */
    public boolean cancelQueued(UUID userId, UUID subscriptionId, String dbKind, LocalDate targetDate, int leadDays,
            Instant now) {
        int cancelled = jdbc.sql("""
                        UPDATE reminders SET state = 'CANCELLED', updated_at = :now
                         WHERE user_id = :userId AND subscription_id = :subscriptionId AND kind = :kind
                           AND target_date = :targetDate AND lead_days = :leadDays AND state = 'QUEUED'
                        """)
                .param("now", now.atOffset(ZoneOffset.UTC))
                .param("userId", userId)
                .param("subscriptionId", subscriptionId)
                .param("kind", dbKind)
                .param("targetDate", targetDate)
                .param("leadDays", leadDays)
                .update();
        if (cancelled == 1) {
            jdbc.sql("""
                            UPDATE outbox_events SET processed_at = :now
                             WHERE id = (SELECT outbox_event_id FROM reminders
                                          WHERE user_id=:userId AND subscription_id=:subscriptionId
                                            AND kind=:kind AND target_date=:targetDate AND lead_days=:leadDays)
                               AND processed_at IS NULL
                            """)
                    .param("now", now.atOffset(ZoneOffset.UTC))
                    .param("userId", userId)
                    .param("subscriptionId", subscriptionId)
                    .param("kind", dbKind)
                    .param("targetDate", targetDate)
                    .param("leadDays", leadDays)
                    .update();
        }
        return cancelled == 1;
    }
}
