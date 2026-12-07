package com.fortis.notifications;

import java.util.List;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.fortis.common.security.CurrentUser;

@RestController
public class NotificationController {

    private final NotificationService notifications;
    private final CurrentUser currentUser;

    public NotificationController(NotificationService notifications, CurrentUser currentUser) {
        this.notifications = notifications;
        this.currentUser = currentUser;
    }

    public record NotificationList(List<NotificationRepository.Notification> notifications) {
    }

    public record PushTokenRequest(
            @NotBlank @Size(max = 255)
            @Pattern(regexp = "^(Expo|Exponent)PushToken\\[[A-Za-z0-9._-]{8,220}]$")
            String token,
            @Pattern(regexp = "^(IOS|ANDROID)$") String platform) {
    }

    @GetMapping("/v1/notifications")
    public NotificationList list(@RequestParam(defaultValue = "50") int limit) {
        return new NotificationList(notifications.list(currentUser.id(), limit));
    }

    public record ReadAllResponse(int updated) {
    }

    @PostMapping("/v1/notifications/{id}/read")
    public java.util.Map<String, Boolean> markRead(@PathVariable UUID id) {
        if (!notifications.markRead(currentUser.id(), id)) {
            throw new NotificationNotFoundException();
        }
        return java.util.Map.of("read", true);
    }

    @PostMapping("/v1/notifications/read-all")
    public ReadAllResponse markAllRead() {
        return new ReadAllResponse(notifications.markAllRead(currentUser.id()));
    }

    @GetMapping("/v1/notifications/push-status")
    public NotificationService.PushStatus pushStatus() {
        return notifications.pushStatus(currentUser.id());
    }

    @PutMapping("/v1/notifications/push-token")
    public NotificationService.PushStatus registerPushToken(@Valid @RequestBody PushTokenRequest request) {
        notifications.registerPushToken(currentUser.id(),
                new NotificationService.PushTokenRequest(request.token(), request.platform()));
        return notifications.pushStatus(currentUser.id());
    }

    @DeleteMapping("/v1/notifications/push-token")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void disablePush() {
        notifications.disablePush(currentUser.id());
    }
}
