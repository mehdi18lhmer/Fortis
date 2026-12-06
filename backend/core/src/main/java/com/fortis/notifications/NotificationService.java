package com.fortis.notifications;

import java.time.Clock;
import java.util.List;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fortis.consent.ConsentService;

@Service
public class NotificationService {

    private static final String PUSH_SOURCE = "PUSH_NOTIFICATION";
    private static final String NOTIFICATIONS_PURPOSE = "NOTIFICATIONS";
    private static final String EXPO_PROVIDER = "EXPO";

    private final NotificationRepository notifications;
    private final PushTokenRepository pushTokens;
    private final ConsentService consents;
    private final Clock clock;

    public NotificationService(NotificationRepository notifications, PushTokenRepository pushTokens,
            ConsentService consents, Clock clock) {
        this.notifications = notifications;
        this.pushTokens = pushTokens;
        this.consents = consents;
        this.clock = clock;
    }

    public List<NotificationRepository.Notification> list(UUID userId, int limit) {
        return notifications.list(userId, Math.clamp(limit, 1, 100));
    }

    public boolean markRead(UUID userId, UUID id) {
        return notifications.markRead(userId, id, clock.instant());
    }

    public int markAllRead(UUID userId) {
        return notifications.markAllRead(userId, clock.instant());
    }

    public record PushStatus(boolean enabled) {
    }

    public PushStatus pushStatus(UUID userId) {
        return new PushStatus(pushTokens.hasActive(userId)
                && consents.isActiveForProvider(userId, PUSH_SOURCE, NOTIFICATIONS_PURPOSE, EXPO_PROVIDER));
    }

    public record PushTokenRequest(String token, String platform) {
    }

    @Transactional
    public void registerPushToken(UUID userId, PushTokenRequest request) {
        if (request.token() == null || request.token().length() > 255
                || !request.token().matches("^(Expo|Exponent)PushToken\\[[A-Za-z0-9._-]{8,220}]$")
                || !List.of("IOS", "ANDROID").contains(request.platform())) {
            throw new InvalidPushTokenException();
        }
        consents.requireActiveForProvider(userId, PUSH_SOURCE, NOTIFICATIONS_PURPOSE, EXPO_PROVIDER);
        pushTokens.register(userId, request.platform(), request.token(), clock.instant());
    }

    @Transactional
    public void disablePush(UUID userId) {
        pushTokens.revokeAll(userId, clock.instant());
        consents.list(userId).stream()
                .filter(consent -> consent.active()
                        && PUSH_SOURCE.equals(consent.sourceType())
                        && NOTIFICATIONS_PURPOSE.equals(consent.purpose())
                        && EXPO_PROVIDER.equals(consent.scope().get("provider")))
                .forEach(consent -> consents.revoke(userId, consent.id()));
    }
}
