package com.fortis.notifications;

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

    /**
     * Saves an in-app "possible overlap" notice once per group (dedup key = the group's identity, so the
     * daily analysis never repeats it; a new member makes a new group and a new notice). Stored as
     * SUPPRESSED: shown in the app's inbox, never pushed (push is for reminders only, V1).
     *
     * @return true if it is new
     */
    public boolean recordOverlap(UUID userId, com.fortis.subscriptions.Overlaps.Overlap overlap, Instant now) {
        return jdbc.sql("""
                        INSERT INTO notifications (user_id, type, due_at, dedup_key, delivery_status, payload)
                        VALUES (:userId, 'POTENTIAL_DUPLICATE', :now, :dedupKey, 'SUPPRESSED',
                                jsonb_build_object('title', :title, 'body', :body,
                                                   'subscriptionId', :subscriptionId,
                                                   'kind', :kind, 'category', :category,
                                                   'mappingVersion', :mappingVersion))
                        ON CONFLICT (user_id, dedup_key) DO NOTHING
                        """)
                .param("userId", userId)
                .param("now", now.atOffset(ZoneOffset.UTC))
                .param("dedupKey", "overlap:" + overlap.key())
                .param("title", com.fortis.subscriptions.Overlaps.title(overlap))
                .param("body", com.fortis.subscriptions.Overlaps.body(overlap))
                .param("subscriptionId", overlap.members().get(0).subscriptionId().toString())
                .param("kind", overlap.kind())
                .param("category", overlap.category())
                .param("mappingVersion", com.fortis.subscriptions.ServiceCategories.VERSION)
                .update() == 1;
    }

    /**
     * An official price change of the user's plan, found by comparing two Research Agent checks (PriceChangeNotifier).
     * Every fact needed to trace it is kept in the payload: both amounts, the source page and both check dates.
     */
    public record PriceChangeNotice(UUID userId, UUID subscriptionId, String dedupKey, String title, String body,
            UUID lookupId, String country, String plan, String currency, String billingCycle, String oldAmount,
            String newAmount, String sourceUrl, Instant previousCheckedAt, Instant checkedAt) {
    }

    /** In-app only in V1 (SUPPRESSED), like overlap notices. @return false when this notice already exists */
    public boolean recordPriceChange(PriceChangeNotice n, Instant now) {
        return jdbc.sql("""
                        INSERT INTO notifications (user_id, type, due_at, dedup_key, delivery_status, payload)
                        VALUES (:userId, 'PRICE_CHANGE', :now, :dedupKey, 'SUPPRESSED',
                                jsonb_build_object('title', :title, 'body', :body, 'subscriptionId', :subscriptionId,
                                                   'lookupId', :lookupId, 'country', :country, 'plan', :plan,
                                                   'currency', :currency, 'billingCycle', :cycle,
                                                   'oldAmount', :oldAmount, 'newAmount', :newAmount,
                                                   'sourceUrl', :sourceUrl, 'previousCheckedAt', :previousCheckedAt,
                                                   'checkedAt', :checkedAt))
                        ON CONFLICT (user_id, dedup_key) DO NOTHING
                        """)
                .param("userId", n.userId())
                .param("now", now.atOffset(ZoneOffset.UTC))
                .param("dedupKey", n.dedupKey())
                .param("title", n.title())
                .param("body", n.body())
                .param("subscriptionId", n.subscriptionId().toString())
                .param("lookupId", n.lookupId().toString())
                .param("country", n.country())
                .param("plan", n.plan())
                .param("currency", n.currency())
                .param("cycle", n.billingCycle())
                .param("oldAmount", n.oldAmount())
                .param("newAmount", n.newAmount())
                .param("sourceUrl", n.sourceUrl())
                .param("previousCheckedAt", n.previousCheckedAt().toString())
                .param("checkedAt", n.checkedAt().toString())
                .update() == 1;
    }

    /** The newest PRICE_CHANGE notice of one subscription created after {@code since}, as its stored facts. */
    public Optional<Map<String, String>> latestPriceChange(UUID userId, UUID subscriptionId, Instant since) {
        return jdbc.sql("""
                        SELECT payload->>'plan' AS plan, payload->>'currency' AS currency,
                               payload->>'billingCycle' AS billing_cycle, payload->>'oldAmount' AS old_amount,
                               payload->>'newAmount' AS new_amount, payload->>'sourceUrl' AS source_url,
                               payload->>'previousCheckedAt' AS previous_checked_at, payload->>'checkedAt' AS checked_at
                          FROM notifications
                         WHERE user_id = :userId AND type = 'PRICE_CHANGE'
                           AND payload->>'subscriptionId' = :subscriptionId AND created_at > :since
                         ORDER BY created_at DESC, id
                         LIMIT 1
                        """)
                .param("userId", userId)
                .param("subscriptionId", subscriptionId.toString())
                .param("since", since.atOffset(ZoneOffset.UTC))
                .query((rs, n) -> {
                    Map<String, String> facts = new java.util.LinkedHashMap<>();
                    for (String column : List.of("plan", "currency", "billing_cycle", "old_amount", "new_amount",
                            "source_url", "previous_checked_at", "checked_at")) {
                        facts.put(column, rs.getString(column));
                    }
                    return facts;
                })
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
