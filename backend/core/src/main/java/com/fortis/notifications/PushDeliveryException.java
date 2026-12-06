package com.fortis.notifications;

final class PushDeliveryException extends RuntimeException {
    PushDeliveryException() {
        super("Push provider rejected the notification");
    }
}
