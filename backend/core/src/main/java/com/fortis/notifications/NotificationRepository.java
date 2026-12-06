package com.fortis.notifications;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class NotificationRepository {

    private final JdbcClient jdbc;

    public NotificationRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public record Notification(
            UUID id,
            String type,
            Instant dueAt,
            Instant createdAt,
            Instant readAt,
            String title,
            String body,
            UUID subscriptionId,
            String deliveryStatus) {
    }

    public record ReminderDelivery(
            UUID id,
            UUID reminderId,
            UUID userId,
            UUID subscriptionId,
            String type,
            String title,
            String body,
            String deliveryStatus) {
    }

    @Transactional
    public Optional<ReminderDelivery> prepareReminder(UUID reminderId, UUID userId, Instant now) {
        jdbc.sql("""
                        INSERT INTO notifications (user_id, type, due_at, dedup_key, payload)
                        SELECT r.user_id,
                               CASE WHEN r.kind = 'TRIAL_END' THEN 'TRIAL' ELSE 'RENEWAL' END,
                               r.due_at,
                               'reminder:' || r.id,
                               jsonb_build_object(
                                   'title', CASE WHEN r.kind = 'TRIAL_END' THEN 'Trial ending soon' ELSE 'Renewal coming up' END,
                                   'body', m.normalized_name || CASE WHEN r.kind = 'TRIAL_END'
                                       THEN ' trial ends on ' ELSE ' renews on ' END || r.target_date::text,
                                   'subscriptionId', r.subscription_id::text)
                          FROM reminders r
                          JOIN subscriptions s ON s.id = r.subscription_id AND s.user_id = r.user_id
                          JOIN merchants m ON m.id = s.merchant_id
                         WHERE r.id = :reminderId AND r.user_id = :userId
                           AND r.state = 'QUEUED' AND r.due_at <= :now
                        ON CONFLICT (user_id, dedup_key) DO NOTHING
                        """)
                .param("reminderId", reminderId)
                .param("userId", userId)
                .param("now", now.atOffset(ZoneOffset.UTC))
                .update();

        return jdbc.sql("""
                        SELECT n.id, n.type, n.delivery_status,
                               n.payload->>'title' AS title, n.payload->>'body' AS body,
                               (n.payload->>'subscriptionId')::uuid AS subscription_id,
                               r.id AS reminder_id, r.user_id
                          FROM notifications n
                          JOIN reminders r ON n.dedup_key = 'reminder:' || r.id
                         WHERE r.id = :reminderId AND r.user_id = :userId
                           AND r.state = 'QUEUED' AND r.due_at <= :now
                        """)
                .param("reminderId", reminderId)
                .param("userId", userId)
                .param("now", now.atOffset(ZoneOffset.UTC))
                .query((rs, row) -> new ReminderDelivery(
                        rs.getObject("id", UUID.class),
                        rs.getObject("reminder_id", UUID.class),
                        rs.getObject("user_id", UUID.class),
                        rs.getObject("subscription_id", UUID.class),
                        rs.getString("type"),
                        rs.getString("title"),
                        rs.getString("body"),
                        rs.getString("delivery_status")))
                .optional();
    }

    public List<String> activePushTokens(UUID userId) {
        return jdbc.sql("""
                        SELECT expo_push_token FROM notification_push_tokens
                         WHERE user_id = :userId AND revoked_at IS NULL
                         ORDER BY created_at
                        """)
                .param("userId", userId)
                .query(String.class)
                .list();
    }

    @Transactional
    public void markReminderSent(ReminderDelivery delivery, Instant now) {
        jdbc.sql("""
                        UPDATE notifications
                           SET delivery_status = 'SENT', sent_at = COALESCE(sent_at, :now)
                         WHERE id = :id AND user_id = :userId AND delivery_status = 'PENDING'
                        """)
                .param("now", now.atOffset(ZoneOffset.UTC))
                .param("id", delivery.id())
                .param("userId", delivery.userId())
                .update();
        jdbc.sql("""
                        UPDATE reminders SET state = 'SENT', updated_at = :now
                         WHERE id = :id AND user_id = :userId AND state = 'QUEUED'
                        """)
                .param("now", now.atOffset(ZoneOffset.UTC))
                .param("id", delivery.reminderId())
                .param("userId", delivery.userId())
                .update();
    }

    @Transactional
    public void markReminderFailed(ReminderDelivery delivery, Instant now) {
        jdbc.sql("""
                        UPDATE notifications SET delivery_status = 'FAILED'
                         WHERE id = :id AND user_id = :userId AND delivery_status = 'PENDING'
                        """)
                .param("id", delivery.id())
                .param("userId", delivery.userId())
                .update();
        jdbc.sql("""
                        UPDATE reminders SET state = 'FAILED', updated_at = :now
                         WHERE id = :id AND user_id = :userId AND state = 'QUEUED'
                        """)
                .param("now", now.atOffset(ZoneOffset.UTC))
                .param("id", delivery.reminderId())
                .param("userId", delivery.userId())
                .update();
    }

    public List<Notification> list(UUID userId, int limit) {
        return jdbc.sql("""
                        SELECT id, type, due_at, created_at, read_at, delivery_status,
                               payload->>'title' AS title, payload->>'body' AS body,
                               (payload->>'subscriptionId')::uuid AS subscription_id
                          FROM notifications
                         WHERE user_id = :userId
                         ORDER BY due_at DESC, id DESC
                         LIMIT :limit
                        """)
                .param("userId", userId)
                .param("limit", limit)
                .query(this::map)
                .list();
    }

    public boolean markRead(UUID userId, UUID notificationId, Instant now) {
        return jdbc.sql("""
                        UPDATE notifications SET read_at = COALESCE(read_at, :now)
                         WHERE user_id = :userId AND id = :id
                        """)
                .param("now", now.atOffset(ZoneOffset.UTC))
                .param("userId", userId)
                .param("id", notificationId)
                .update() == 1;
    }

    public int markAllRead(UUID userId, Instant now) {
        return jdbc.sql("""
                        UPDATE notifications SET read_at = :now
                         WHERE user_id = :userId AND read_at IS NULL
                        """)
                .param("now", now.atOffset(ZoneOffset.UTC))
                .param("userId", userId)
                .update();
    }

    private Notification map(ResultSet rs, int row) throws SQLException {
        OffsetDateTime readAt = rs.getObject("read_at", OffsetDateTime.class);
        return new Notification(
                rs.getObject("id", UUID.class),
                rs.getString("type"),
                rs.getObject("due_at", OffsetDateTime.class).toInstant(),
                rs.getObject("created_at", OffsetDateTime.class).toInstant(),
                readAt == null ? null : readAt.toInstant(),
                rs.getString("title"),
                rs.getString("body"),
                rs.getObject("subscription_id", UUID.class),
                rs.getString("delivery_status"));
    }
}
