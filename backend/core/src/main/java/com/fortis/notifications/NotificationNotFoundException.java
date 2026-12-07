package com.fortis.notifications;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;

@ResponseStatus(HttpStatus.NOT_FOUND)
final class NotificationNotFoundException extends RuntimeException {
    NotificationNotFoundException() {
        super("Notification not found");
    }
}
