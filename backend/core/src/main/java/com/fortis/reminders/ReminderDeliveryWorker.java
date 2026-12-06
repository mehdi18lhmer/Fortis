package com.fortis.reminders;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import com.fortis.common.outbox.JdbcOutbox;
import com.fortis.common.outbox.OutboxEvent;

/** Processes due reminder outbox rows; without a configured provider it leaves them safely pending. */
@Component
public class ReminderDeliveryWorker {
    private static final Logger log = LoggerFactory.getLogger(ReminderDeliveryWorker.class);
    private static final int BATCH = 25;
    private static final Duration LEASE = Duration.ofMinutes(2);

    private final JdbcOutbox outbox;
    private final JdbcClient jdbc;
    private final ObjectProvider<ReminderNotificationSender> senders;
    private final TransactionTemplate transactions;
    private final Clock clock;
    private final int maxAttempts;
    private final Duration firstBackoff;

    public ReminderDeliveryWorker(JdbcOutbox outbox, JdbcClient jdbc,
            ObjectProvider<ReminderNotificationSender> senders, TransactionTemplate transactions, Clock clock,
            @Value("${fortis.reminders.max-attempts:6}") int maxAttempts,
            @Value("${fortis.reminders.first-backoff:PT30S}") Duration firstBackoff) {
        this.outbox = outbox;
        this.jdbc = jdbc;
        this.senders = senders;
        this.transactions = transactions;
        this.clock = clock;
        this.maxAttempts = maxAttempts;
        this.firstBackoff = firstBackoff;
    }

    @Scheduled(fixedDelayString = "${fortis.workers.poll-interval:PT5S}")
    public void poll() { processDue(); }

    public int processDue() {
        ReminderNotificationSender sender = senders.getIfAvailable();
        if (sender == null) return 0; // Provider integration is intentionally an explicit deployment choice.
        var events = outbox.claimDue(OutboxEvent.EventTypes.REMINDER_DUE, BATCH, LEASE);
        events.forEach(event -> deliver(event, sender));
        return events.size();
    }

    private void deliver(OutboxEvent event, ReminderNotificationSender sender) {
        try {
            transactions.execute(status -> {
                Prepared prepared = prepare(event);
                if (prepared == null || prepared.suppressed()) return null;
                // Keep the reminder row locked until the provider call and final state commit. A
                // cancellation that commits first is observed above; a concurrent cancellation
                // waits until this already-started delivery is complete.
                sender.send(prepared.userId(), prepared.dedupKey(), prepared.notice());
                jdbc.sql("UPDATE notifications SET delivery_status='SENT', sent_at=:now, error_code=NULL WHERE user_id=:user AND dedup_key=:key AND delivery_status='PENDING'")
                        .param("now", now()).param("user", prepared.userId()).param("key", prepared.dedupKey()).update();
                jdbc.sql("UPDATE reminders SET state='SENT' WHERE id=:id AND user_id=:user AND state='QUEUED'")
                        .param("id", prepared.reminderId()).param("user", prepared.userId()).update();
                outbox.markProcessed(event.id());
                return null;
            });
        } catch (RuntimeException failure) {
            boolean terminal = event.retryCount() + 1 >= maxAttempts;
            UUID userId = UUID.fromString(String.valueOf(event.payload().get("userId")));
            String key = "reminder:" + event.aggregateId();
            transactions.executeWithoutResult(status -> jdbc.sql("""
                    INSERT INTO notifications (user_id,type,due_at,dedup_key,delivery_status,attempt_count,last_attempt_at,error_code,payload)
                    SELECT r.user_id, CASE WHEN r.kind='TRIAL_END' THEN 'TRIAL' ELSE r.kind END,
                           r.due_at,:key,:state,1,:now,'DELIVERY_FAILED','{}'::jsonb
                      FROM reminders r WHERE r.id=:id AND r.user_id=:user
                    ON CONFLICT (user_id,dedup_key) DO UPDATE SET
                           delivery_status=:state, attempt_count=notifications.attempt_count+1,
                           last_attempt_at=:now,error_code='DELIVERY_FAILED'
                    """)
                    .param("key", key).param("state", terminal ? "FAILED" : "PENDING").param("now", now())
                    .param("id", event.aggregateId()).param("user", userId).update());
            outbox.failWithBackoff(event, "DELIVERY_FAILED", maxAttempts, firstBackoff);
            if (terminal) transactions.executeWithoutResult(status -> jdbc.sql("UPDATE reminders SET state='FAILED' WHERE id=:id AND user_id=:user AND state='QUEUED'")
                    .param("id", event.aggregateId()).param("user", userId).update());
            log.warn("Reminder delivery failed event={} attempt={} terminal={} exceptionType={}", event.id(),
                    event.retryCount() + 1, terminal, failure.getClass().getName());
        }
    }

    private Prepared prepare(OutboxEvent event) {
        Object userValue = event.payload().get("userId");
        UUID payloadUser = UUID.fromString(String.valueOf(userValue));
        var result = jdbc.sql("""
                        SELECT r.user_id, r.state, r.kind, r.target_date,
                               r.due_at, u.timezone, s.state AS subscription_state,
                               m.normalized_name AS merchant,
                               EXISTS (SELECT 1 FROM consents c WHERE c.user_id=r.user_id
                                   AND c.purpose='NOTIFICATIONS' AND c.revoked_at IS NULL) AS has_consent
                          FROM reminders r JOIN users u ON u.id=r.user_id
                          JOIN subscriptions s ON s.user_id=r.user_id AND s.id=r.subscription_id
                          JOIN merchants m ON m.id=s.merchant_id
                         WHERE r.id=:id AND r.user_id=:user FOR UPDATE OF r
                        """)
                .param("id", event.aggregateId()).param("user", payloadUser)
                .query((rs, n) -> java.util.Map.<String, Object>ofEntries(
                        java.util.Map.entry("user_id", rs.getObject("user_id", UUID.class)),
                        java.util.Map.entry("state", rs.getString("state")),
                        java.util.Map.entry("kind", rs.getString("kind")),
                        java.util.Map.entry("target_date", rs.getObject("target_date", LocalDate.class)),
                        java.util.Map.entry("due_at", rs.getObject("due_at", OffsetDateTime.class)),
                        java.util.Map.entry("timezone", rs.getString("timezone")),
                        java.util.Map.entry("subscription_state", rs.getString("subscription_state")),
                        java.util.Map.entry("merchant", rs.getString("merchant")),
                        java.util.Map.entry("has_consent", rs.getBoolean("has_consent"))))
                .optional();
        if (result.isEmpty()) { outbox.markProcessed(event.id()); return null; }
        var row = result.get();
        UUID userId = (UUID) row.get("user_id");
        if (!"QUEUED".equals(row.get("state"))) { outbox.markProcessed(event.id()); return null; }
        LocalDate targetDate = (LocalDate) row.get("target_date");
        OffsetDateTime dueAt = (OffsetDateTime) row.get("due_at");
        ZoneId zone = safeZone((String) row.get("timezone"));
        if (dueAt.isAfter(now())) { outbox.deferUntil(event.id(), dueAt.toInstant()); return null; }
        boolean suppressed = targetDate.isBefore(LocalDate.now(clock.withZone(zone)))
                || "CANCELLED_CONFIRMED".equals(row.get("subscription_state"))
                || "EXPIRED".equals(row.get("subscription_state"))
                || !Boolean.TRUE.equals(row.get("has_consent"));
        String key = "reminder:" + event.aggregateId();
        if (suppressed) {
            jdbc.sql("INSERT INTO notifications (user_id,type,due_at,dedup_key,delivery_status,payload) VALUES (:user,:type,:due,:key,'SUPPRESSED','{}'::jsonb) ON CONFLICT (user_id,dedup_key) DO UPDATE SET delivery_status='SUPPRESSED'")
                    .param("user", userId).param("type", notificationType((String) row.get("kind"))).param("due", dueAt)
                    .param("key", key).update();
            jdbc.sql("UPDATE reminders SET state='SUPPRESSED' WHERE id=:id AND user_id=:user AND state='QUEUED'")
                    .param("id", event.aggregateId()).param("user", userId).update();
            outbox.markProcessed(event.id());
            return new Prepared(event.aggregateId(), userId, key, null, true);
        }
        jdbc.sql("INSERT INTO notifications (user_id,type,due_at,dedup_key,delivery_status,payload) VALUES (:user,:type,:due,:key,'PENDING','{}'::jsonb) ON CONFLICT (user_id,dedup_key) DO NOTHING")
                .param("user", userId).param("type", notificationType((String) row.get("kind"))).param("due", dueAt).param("key", key).update();
        jdbc.sql("UPDATE notifications SET attempt_count=attempt_count+1,last_attempt_at=:now,error_code=NULL WHERE user_id=:user AND dedup_key=:key AND delivery_status='PENDING'")
                .param("now", now()).param("user", userId).param("key", key).update();
        var notice = new ReminderNotificationSender.Notice((String) row.get("merchant"),
                (String) row.get("kind"), targetDate);
        return new Prepared(event.aggregateId(), userId, key, notice, false);
    }

    private OffsetDateTime now() { return clock.instant().atOffset(ZoneOffset.UTC); }
    private static ZoneId safeZone(String value) {
        try { return ZoneId.of(value); } catch (RuntimeException ignored) { return ZoneOffset.UTC; }
    }
    private static String notificationType(String reminderKind) {
        return "TRIAL_END".equals(reminderKind) ? "TRIAL" : reminderKind;
    }
    private record Prepared(UUID reminderId, UUID userId, String dedupKey,
            ReminderNotificationSender.Notice notice, boolean suppressed) { }
}
