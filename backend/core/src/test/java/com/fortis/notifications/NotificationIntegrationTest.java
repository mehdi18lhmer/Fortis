package com.fortis.notifications;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionTemplate;

import com.fortis.analysis.AnalysisRunResponse;
import com.fortis.consent.ConsentRequest;
import com.fortis.consent.ConsentService;
import com.fortis.reminders.ReminderPreferenceRepository;
import com.fortis.reminders.ReminderService;
import com.fortis.support.IntegrationTest;
import com.fortis.support.TestUsers;

@IntegrationTest
class NotificationIntegrationTest {

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private MockMvc mvc;

    @Autowired
    private NotificationService notifications;

    @Autowired
    private ConsentService consents;

    @Autowired
    private ReminderPreferenceRepository preferences;

    @Autowired
    private ReminderService reminders;

    @Autowired
    private ReminderDeliveryWorker worker;

    @Autowired
    private TransactionTemplate transaction;

    @MockitoBean
    private PushGateway pushGateway;

    private UUID user;
    private UUID otherUser;
    private UUID notificationId;
    private UUID subscriptionId;
    private String pushToken;

    @BeforeEach
    void setUp() {
        user = TestUsers.create(jdbc);
        otherUser = TestUsers.create(jdbc);
        pushToken = "ExpoPushToken[" + UUID.randomUUID().toString().replace("-", "") + "]";
        notificationId = jdbc.sql("""
                        INSERT INTO notifications (user_id, type, due_at, dedup_key, payload)
                        VALUES (:userId, 'RENEWAL', now(), :dedupKey,
                                CAST(:payload AS jsonb))
                        RETURNING id
                        """)
                .param("userId", user)
                .param("dedupKey", UUID.randomUUID().toString())
                .param("payload", "{\"title\":\"Renewal\",\"body\":\"Open Fortis\"}")
                .query(UUID.class)
                .single();
        UUID merchantId = jdbc.sql("INSERT INTO merchants (normalized_name) VALUES (:name) RETURNING id")
                .param("name", "Reminder test " + UUID.randomUUID())
                .query(UUID.class)
                .single();
        subscriptionId = jdbc.sql("""
                        INSERT INTO subscriptions (user_id, merchant_id, next_renewal, next_renewal_basis, state)
                        VALUES (:userId, :merchantId, :renewal, 'USER_PROVIDED', 'LIKELY')
                        RETURNING id
                        """)
                .param("userId", user)
                .param("merchantId", merchantId)
                .param("renewal", LocalDate.now(ZoneOffset.UTC).plusDays(14))
                .query(UUID.class)
                .single();
    }

    @AfterEach
    void clearPushMock() {
        org.mockito.Mockito.reset(pushGateway);
    }

    @Test
    void notificationInboxAndReadOperationsAreUserScoped() throws Exception {
        mvc.perform(get("/v1/notifications").with(TestUsers.as(user)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.notifications.length()").value(1))
                .andExpect(jsonPath("$.notifications[0].readAt").doesNotExist());

        mvc.perform(post("/v1/notifications/" + notificationId + "/read").with(TestUsers.as(otherUser)))
                .andExpect(status().isNotFound());

        assertThat(notifications.markRead(user, notificationId)).isTrue();
        assertThat(notifications.markRead(user, notificationId)).isTrue();
        assertThat(notifications.markRead(otherUser, notificationId)).isFalse();
        assertThat(jdbc.sql("SELECT read_at IS NOT NULL FROM notifications WHERE id = :id")
                .param("id", notificationId).query(Boolean.class).single()).isTrue();
    }

    @Test
    void reminderPreferencesArePerUserAndRestrictedToSupportedValues() {
        assertThat(preferences.get(user).renewalLeadDays()).isEqualTo(7);
        assertThat(preferences.update(user, 3).renewalLeadDays()).isEqualTo(3);
        assertThat(preferences.get(user).renewalLeadDays()).isEqualTo(3);
        assertThat(preferences.get(otherUser).renewalLeadDays()).isNotEqualTo(3);
        assertThatThrownBy(() -> preferences.update(user, 2))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void pushTokensRequireConsentAndCannotBeClaimedByAnotherActiveUser() {
        assertThatThrownBy(() -> notifications.registerPushToken(user,
                new NotificationService.PushTokenRequest(pushToken, "ANDROID")))
                .isInstanceOf(RuntimeException.class);

        consents.grant(user, new ConsentRequest("PUSH_NOTIFICATION", "NOTIFICATIONS",
                Map.of("provider", "EXPO"), "consent-v1-draft"));
        notifications.registerPushToken(user,
                new NotificationService.PushTokenRequest(pushToken, "ANDROID"));
        assertThat(notifications.pushStatus(user).enabled()).isTrue();

        consents.grant(otherUser, new ConsentRequest("PUSH_NOTIFICATION", "NOTIFICATIONS",
                Map.of("provider", "EXPO"), "consent-v1-draft"));
        assertThatThrownBy(() -> notifications.registerPushToken(otherUser,
                new NotificationService.PushTokenRequest(pushToken, "ANDROID")))
                .isInstanceOf(PushTokenOwnershipConflictException.class);

        notifications.disablePush(user);
        assertThat(notifications.pushStatus(user).enabled()).isFalse();
        assertThat(jdbc.sql("""
                        SELECT revoked_at IS NOT NULL FROM notification_push_tokens
                         WHERE user_id = :userId
                        """)
                .param("userId", user)
                .query(Boolean.class)
                .single()).isTrue();
    }

    @Test
    void dueReminderCreatesOneInboxItemWithoutPushConsent() {
        UUID reminderId = queueReminder();

        assertThat(worker.processDue()).isEqualTo(1);

        assertThat(jdbc.sql("""
                        SELECT count(*) FROM notifications
                         WHERE user_id = :userId AND dedup_key = :dedupKey
                        """)
                .param("userId", user)
                .param("dedupKey", "reminder:" + reminderId)
                .query(Integer.class)
                .single()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT state FROM reminders WHERE id = :id")
                .param("id", reminderId).query(String.class).single()).isEqualTo("SENT");
        verify(pushGateway, never()).send(org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(), anyMap());
    }

    @Test
    void cancelledReminderIsNotDelivered() {
        UUID reminderId = queueReminder();
        jdbc.sql("UPDATE reminders SET state = 'CANCELLED' WHERE id = :id").param("id", reminderId).update();

        assertThat(worker.processDue()).isEqualTo(1);

        assertThat(jdbc.sql("SELECT count(*) FROM notifications WHERE dedup_key = :key")
                .param("key", "reminder:" + reminderId).query(Integer.class).single()).isZero();
        verify(pushGateway, never()).send(org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(), anyMap());
    }

    @Test
    void pushFailureRetriesTheSameInboxItemAndKeepsPayloadGeneric() {
        consents.grant(user, new ConsentRequest("PUSH_NOTIFICATION", "NOTIFICATIONS",
                Map.of("provider", "EXPO"), "consent-v1-draft"));
        notifications.registerPushToken(user,
                new NotificationService.PushTokenRequest(pushToken, "ANDROID"));
        UUID reminderId = queueReminder();
        doThrow(new PushDeliveryException()).when(pushGateway).send(
                eq(pushToken), eq("Renewal reminder"),
                eq("Open Fortis to see the details."), anyMap());

        assertThat(worker.processDue()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT retry_count FROM outbox_events WHERE id = (SELECT outbox_event_id FROM reminders WHERE id = :id)")
                .param("id", reminderId).query(Integer.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT count(*) FROM notifications WHERE dedup_key = :key")
                .param("key", "reminder:" + reminderId).query(Integer.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT delivery_status FROM notifications WHERE dedup_key = :key")
                .param("key", "reminder:" + reminderId).query(String.class).single()).isEqualTo("PENDING");

        jdbc.sql("UPDATE outbox_events SET available_at = now() - interval '1 minute' WHERE id = (SELECT outbox_event_id FROM reminders WHERE id = :id)")
                .param("id", reminderId).update();
        org.mockito.Mockito.reset(pushGateway);

        assertThat(worker.processDue()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT count(*) FROM notifications WHERE dedup_key = :key")
                .param("key", "reminder:" + reminderId).query(Integer.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT delivery_status FROM notifications WHERE dedup_key = :key")
                .param("key", "reminder:" + reminderId).query(String.class).single()).isEqualTo("SENT");
        verify(pushGateway).send(eq(pushToken), eq("Renewal reminder"),
                eq("Open Fortis to see the details."), anyMap());
    }

    /**
     * Queues one reminder and makes it due. "Due" is set a minute in the past on purpose: the worker compares
     * with the JVM clock, this UPDATE uses the database clock, and when PostgreSQL runs in a VM (Colima,
     * Docker Desktop) its clock can be a fraction of a second ahead — a plain now() then looks "not yet due".
     */
    private UUID queueReminder() {
        LocalDate target = LocalDate.now(ZoneOffset.UTC).plusDays(14);
        AnalysisRunResponse.Candidate candidate = new AnalysisRunResponse.Candidate(
                subscriptionId.toString(), "RENEWAL_UPCOMING", target, 1, target.minusDays(1),
                target.minusDays(1), 1, false, "USER_PROVIDED", List.of(), "reminder-test");
        transaction.executeWithoutResult(tx -> reminders.queueDue(user, candidate, ZoneOffset.UTC));
        UUID reminderId = jdbc.sql("SELECT id FROM reminders WHERE user_id = :userId AND subscription_id = :subscriptionId")
                .param("userId", user)
                .param("subscriptionId", subscriptionId)
                .query(UUID.class)
                .single();
        jdbc.sql("UPDATE reminders SET due_at = now() - interval '1 minute' WHERE id = :id").param("id", reminderId).update();
        jdbc.sql("UPDATE outbox_events SET available_at = now() - interval '1 minute' WHERE id = (SELECT outbox_event_id FROM reminders WHERE id = :id)")
                .param("id", reminderId).update();
        return reminderId;
    }
}
