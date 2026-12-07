package com.fortis.notifications;

import java.time.Clock;
import java.util.Map;
import java.util.UUID;

import org.springframework.stereotype.Service;

import com.fortis.common.outbox.OutboxEvent;
import com.fortis.consent.ConsentGate;

@Service
public class NotificationDeliveryService {

    private static final String PUSH_SOURCE = "PUSH_NOTIFICATION";
    private static final String NOTIFICATIONS_PURPOSE = "NOTIFICATIONS";
    private static final String EXPO_PROVIDER = "EXPO";

    private final NotificationRepository notifications;
    private final PushGateway push;
    private final ConsentGate consents;
    private final Clock clock;

    public NotificationDeliveryService(NotificationRepository notifications, PushGateway push,
            ConsentGate consents, Clock clock) {
        this.notifications = notifications;
        this.push = push;
        this.consents = consents;
        this.clock = clock;
    }

    public boolean deliver(OutboxEvent event) {
        UUID userId = UUID.fromString(String.valueOf(event.payload().get("userId")));
        UUID reminderId = UUID.fromString(String.valueOf(event.payload().get("reminderId")));
        var delivery = notifications.prepareReminder(reminderId, userId, clock.instant());
        if (delivery.isEmpty()) {
            return false;
        }
        var notice = delivery.get();
        if (!"PENDING".equals(notice.deliveryStatus())) {
            return true;
        }

        if (consents.isActiveForProvider(userId, PUSH_SOURCE, NOTIFICATIONS_PURPOSE, EXPO_PROVIDER)) {
            for (String token : notifications.activePushTokens(userId)) {
                String title = "TRIAL".equals(notice.type()) ? "Trial ending soon" : "Renewal reminder";
                push.send(token, title, "Open Fortis to see the details.",
                        Map.of("notificationId", notice.id().toString()));
            }
        }
        notifications.markReminderSent(notice, clock.instant());
        return true;
    }

    public void failed(OutboxEvent event) {
        UUID userId = UUID.fromString(String.valueOf(event.payload().get("userId")));
        UUID reminderId = UUID.fromString(String.valueOf(event.payload().get("reminderId")));
        notifications.prepareReminder(reminderId, userId, clock.instant())
                .ifPresent(notice -> notifications.markReminderFailed(notice, clock.instant()));
    }
}
