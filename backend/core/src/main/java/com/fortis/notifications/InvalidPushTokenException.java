package com.fortis.notifications;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;

@ResponseStatus(HttpStatus.BAD_REQUEST)
final class InvalidPushTokenException extends RuntimeException {
    InvalidPushTokenException() {
        super("Invalid push token");
    }
}
