package com.fortis.reminders;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;

import com.fortis.analysis.AnalysisRunResponse;
import com.fortis.support.IntegrationTest;
import com.fortis.support.TestUsers;

/**
 * STEP A — "Store the reminder and its outbox event in one transaction" (§18 step 7), on real
 * PostgreSQL. This is the test for your TODO in ReminderService.queueDue().
 *
 * Run only this class: ./mvnw test -Dtest=ReminderServiceIntegrationTest
 */
@IntegrationTest
class ReminderServiceIntegrationTest {

    private static final ZoneId CASABLANCA = ZoneId.of("Africa/Casablanca");
    private static final LocalDate TARGET = LocalDate.parse("2030-01-21");

    @Autowired
    private ReminderService reminders;

    @Autowired
    private TransactionTemplate transaction;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private ReminderDeliveryWorker delivery;

    @MockitoBean
    private ReminderNotificationSender sender;

    private UUID user;
    private UUID subscription;

    @BeforeEach
    void setUp() {
        user = TestUsers.create(jdbc);
        UUID merchant = jdbc.sql("INSERT INTO merchants (normalized_name) VALUES (:n) RETURNING id")
                .param("n", "Synthetic " + UUID.randomUUID()).query(UUID.class).single();
        subscription = jdbc.sql("""
                        INSERT INTO subscriptions (user_id, merchant_id, next_renewal, next_renewal_basis, state)
                        VALUES (:u, :m, :r, 'USER_PROVIDED', 'LIKELY') RETURNING id""")
                .param("u", user).param("m", merchant).param("r", TARGET).query(UUID.class).single();
    }

    private AnalysisRunResponse.Candidate candidate(int leadDays, LocalDate notifyOn) {
        return new AnalysisRunResponse.Candidate(subscription.toString(), "RENEWAL_UPCOMING", TARGET, leadDays,
                TARGET.minusDays(leadDays), notifyOn, leadDays, false, "USER_PROVIDED", List.of(), "k");
    }

    private boolean queueInTransaction(AnalysisRunResponse.Candidate candidate) {
        return transaction.execute(tx -> reminders.queueDue(user, candidate, CASABLANCA));
    }

    @Test
    void queuesTheReminderAndItsOutboxEventLinkedTogether() {
        assertThat(queueInTransaction(candidate(7, TARGET.minusDays(7)))).isTrue();

        Map<String, Object> reminder = jdbc.sql("""
                        SELECT id, kind, target_date, lead_days, state, outbox_event_id, due_at
                          FROM reminders WHERE user_id = :u""")
                .param("u", user).query().singleRow();
        assertThat(reminder).containsEntry("kind", "RENEWAL").containsEntry("state", "QUEUED");
        assertThat(((Number) reminder.get("lead_days")).intValue()).isEqualTo(7);
        assertThat(reminder.get("target_date").toString()).isEqualTo("2030-01-21");
        // due at 09:00 Casablanca time on the notify day
        assertThat(((java.sql.Timestamp) reminder.get("due_at")).toInstant())
                .isEqualTo(TARGET.minusDays(7).atTime(9, 0).atZone(CASABLANCA).toInstant());

        Map<String, Object> event = jdbc.sql("""
                        SELECT event_type, aggregate_id, payload::text AS payload, idempotency_key
                          FROM outbox_events WHERE id = :id""")
                .param("id", reminder.get("outbox_event_id")).query().singleRow();
        assertThat(event).containsEntry("event_type", "REMINDER_DUE").containsEntry("aggregate_id", reminder.get("id"))
                .containsEntry("idempotency_key", "reminder-due:" + reminder.get("id"));
        assertThat((String) event.get("payload")).contains(user.toString()).doesNotContain("Synthetic");
    }

    @Test
    void queueingTheSameReminderAgainChangesNothing() {
        queueInTransaction(candidate(1, TARGET.minusDays(1)));

        assertThat(queueInTransaction(candidate(1, TARGET.minusDays(1)))).isFalse();

        assertThat(jdbc.sql("SELECT count(*) FROM reminders WHERE user_id = :u").param("u", user)
                .query(Integer.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("""
                        SELECT count(*) FROM outbox_events
                         WHERE event_type = 'REMINDER_DUE' AND payload->>'userId' = :u""")
                .param("u", user.toString()).query(Integer.class).single()).isEqualTo(1);
    }

    @Test
    void aLateReminderIsDueNow() {
        Instant before = Instant.now();
        queueInTransaction(candidate(7, LocalDate.parse("2020-01-01"))); // notify day long gone

        Instant dueAt = jdbc.sql("SELECT due_at FROM reminders WHERE user_id = :u").param("u", user)
                .query(java.sql.Timestamp.class).single().toInstant();
        assertThat(dueAt).isAfterOrEqualTo(before.minusSeconds(1)).isBefore(Instant.now().plusSeconds(1));
    }

    @Test
    void refusesToRunOutsideATransaction() {
        // propagation = MANDATORY: without a surrounding transaction Spring refuses the call.
        assertThatThrownBy(() -> reminders.queueDue(user, candidate(7, TARGET.minusDays(7)), CASABLANCA))
                .isInstanceOf(IllegalTransactionStateException.class);
    }

    @Test
    void ifTheTransactionFailsNeitherTheReminderNorTheEventIsSaved() {
        assertThatThrownBy(() -> transaction.executeWithoutResult(tx -> {
            reminders.queueDue(user, candidate(7, TARGET.minusDays(7)), CASABLANCA);
            throw new IllegalStateException("something later in the same transaction failed");
        })).isInstanceOf(IllegalStateException.class);

        assertThat(jdbc.sql("SELECT count(*) FROM reminders WHERE user_id = :u").param("u", user)
                .query(Integer.class).single()).isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM outbox_events WHERE payload->>'userId' = :u AND event_type = 'REMINDER_DUE'")
                .param("u", user.toString()).query(Integer.class).single()).isZero();
    }

    @Test
    void onlyQueuedRemindersAreCancelledNeverSentOnes() {
        queueInTransaction(candidate(7, TARGET.minusDays(7)));
        queueInTransaction(candidate(1, TARGET.minusDays(1)));
        jdbc.sql("UPDATE reminders SET state = 'SENT' WHERE user_id = :u AND lead_days = 1").param("u", user).update();

        var queued = new AnalysisRunResponse.Superseded(subscription.toString(), "RENEWAL_UPCOMING", TARGET, 7, "QUEUED", "TARGET_DATE_CHANGED");
        var delivered = new AnalysisRunResponse.Superseded(subscription.toString(), "RENEWAL_UPCOMING", TARGET, 1, "DELIVERED", "TARGET_DATE_CHANGED");

        Boolean cancelledQueued = transaction.execute(tx -> reminders.cancelSuperseded(user, queued));
        Boolean cancelledDelivered = transaction.execute(tx -> reminders.cancelSuperseded(user, delivered));
        assertThat(cancelledQueued).isTrue();
        assertThat(cancelledDelivered).isFalse();
        assertThat(jdbc.sql("SELECT lead_days || ':' || state FROM reminders WHERE user_id = :u ORDER BY lead_days")
                .param("u", user).query(String.class).list()).containsExactly("1:SENT", "7:CANCELLED");
    }

    private UUID queueDueForDelivery() {
        queueInTransaction(candidate(7, LocalDate.parse("2020-01-01")));
        return jdbc.sql("SELECT id FROM reminders WHERE user_id=:u").param("u", user).query(UUID.class).single();
    }

    private void grantNotificationConsent() {
        jdbc.sql("INSERT INTO consents (user_id,source_type,purpose,policy_version) VALUES (:u,'OTHER','NOTIFICATIONS','test-v1')")
                .param("u", user).update();
    }

    @Test
    void sendsDueReminderOnceAndRecordsDelivery() {
        grantNotificationConsent();
        UUID reminder = queueDueForDelivery();
        doNothing().when(sender).send(org.mockito.ArgumentMatchers.eq(user),
                org.mockito.ArgumentMatchers.eq("reminder:" + reminder), org.mockito.ArgumentMatchers.any());

        assertThat(delivery.processDue()).isEqualTo(1);
        assertThat(delivery.processDue()).isZero();
        assertThat(jdbc.sql("SELECT state FROM reminders WHERE id=:id").param("id", reminder).query(String.class).single())
                .isEqualTo("SENT");
        assertThat(jdbc.sql("SELECT delivery_status FROM notifications WHERE dedup_key=:key")
                .param("key", "reminder:" + reminder).query(String.class).single()).isEqualTo("SENT");
        assertThat(jdbc.sql("SELECT attempt_count FROM notifications WHERE dedup_key=:key")
                .param("key", "reminder:" + reminder).query(Integer.class).single()).isEqualTo(1);
        verify(sender, times(1)).send(org.mockito.ArgumentMatchers.eq(user),
                org.mockito.ArgumentMatchers.eq("reminder:" + reminder), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void retriesProviderFailureUsingStableDeduplicationKey() {
        grantNotificationConsent();
        UUID reminder = queueDueForDelivery();
        doThrow(new IllegalStateException("provider unavailable")).doNothing().when(sender).send(
                org.mockito.ArgumentMatchers.eq(user), org.mockito.ArgumentMatchers.eq("reminder:" + reminder),
                org.mockito.ArgumentMatchers.any());

        delivery.processDue();
        assertThat(jdbc.sql("SELECT retry_count FROM outbox_events WHERE idempotency_key=:key")
                .param("key", "reminder-due:" + reminder).query(Integer.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT attempt_count FROM notifications WHERE dedup_key=:key")
                .param("key", "reminder:" + reminder).query(Integer.class).single()).isEqualTo(1);
        jdbc.sql("UPDATE outbox_events SET available_at=now() WHERE idempotency_key=:key")
                .param("key", "reminder-due:" + reminder).update();

        delivery.processDue();
        assertThat(jdbc.sql("SELECT state FROM reminders WHERE id=:id").param("id", reminder).query(String.class).single())
                .isEqualTo("SENT");
        assertThat(jdbc.sql("SELECT attempt_count FROM notifications WHERE dedup_key=:key")
                .param("key", "reminder:" + reminder).query(Integer.class).single()).isEqualTo(2);
        verify(sender, times(2)).send(org.mockito.ArgumentMatchers.eq(user),
                org.mockito.ArgumentMatchers.eq("reminder:" + reminder), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void remindersWithoutNotificationConsentAreSuppressed() {
        UUID reminder = queueDueForDelivery();
        delivery.processDue();
        assertThat(jdbc.sql("SELECT state FROM reminders WHERE id=:id").param("id", reminder).query(String.class).single())
                .isEqualTo("SUPPRESSED");
        assertThat(jdbc.sql("SELECT delivery_status FROM notifications WHERE dedup_key=:key")
                .param("key", "reminder:" + reminder).query(String.class).single()).isEqualTo("SUPPRESSED");
        verify(sender, times(0)).send(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any());
    }

    @Test
    void terminalProviderFailureIsRecordedAndNeverRetriedAfterLimit() {
        grantNotificationConsent();
        UUID reminder = queueDueForDelivery();
        doThrow(new IllegalStateException("provider unavailable")).when(sender).send(
                org.mockito.ArgumentMatchers.eq(user), org.mockito.ArgumentMatchers.eq("reminder:" + reminder),
                org.mockito.ArgumentMatchers.any());

        for (int attempt = 0; attempt < 6; attempt++) {
            jdbc.sql("UPDATE outbox_events SET available_at=now() WHERE idempotency_key=:key")
                    .param("key", "reminder-due:" + reminder).update();
            delivery.processDue();
        }
        assertThat(jdbc.sql("SELECT state FROM reminders WHERE id=:id").param("id", reminder)
                .query(String.class).single()).isEqualTo("FAILED");
        assertThat(jdbc.sql("SELECT delivery_status FROM notifications WHERE dedup_key=:key")
                .param("key", "reminder:" + reminder).query(String.class).single()).isEqualTo("FAILED");
        assertThat(jdbc.sql("SELECT processed_at FROM outbox_events WHERE idempotency_key=:key")
                .param("key", "reminder-due:" + reminder).query(java.time.OffsetDateTime.class).optional()).isPresent();
    }
}
