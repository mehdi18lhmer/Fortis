package com.fortis.reminders;

import java.time.LocalDate;
import java.util.UUID;

/** Adapter boundary for an approved push/email provider. Forward the stable key when supported. */
public interface ReminderNotificationSender {
    void send(UUID userId, String deduplicationKey, Notice notice);

    record Notice(String merchant, String kind, LocalDate targetDate) { }
}
