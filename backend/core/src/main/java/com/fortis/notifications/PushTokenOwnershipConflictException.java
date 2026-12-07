package com.fortis.notifications;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;

@ResponseStatus(HttpStatus.CONFLICT)
final class PushTokenOwnershipConflictException extends RuntimeException {
    PushTokenOwnershipConflictException() {
        super("Push token is already assigned to another active account");
    }
}
