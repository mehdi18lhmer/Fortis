package com.fortis.notifications;

import java.time.Duration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.fortis.common.outbox.JdbcOutbox;
import com.fortis.common.outbox.OutboxEvent;

@Component
public class ReminderDeliveryWorker {

    private static final Logger log = LoggerFactory.getLogger(ReminderDeliveryWorker.class);
    static final int BATCH = 20;
    static final int MAX_ATTEMPTS = 6;
    static final Duration LEASE = Duration.ofMinutes(2);
    static final Duration FIRST_BACKOFF = Duration.ofSeconds(30);

    private final JdbcOutbox outbox;
    private final NotificationDeliveryService delivery;

    public ReminderDeliveryWorker(JdbcOutbox outbox, NotificationDeliveryService delivery) {
        this.outbox = outbox;
        this.delivery = delivery;
    }

    @Scheduled(fixedDelayString = "${fortis.workers.poll-interval:PT5S}")
    public void poll() {
        processDue();
    }

    public int processDue() {
        var events = outbox.claimDue(OutboxEvent.EventTypes.REMINDER_DUE, BATCH, LEASE);
        for (OutboxEvent event : events) {
            try {
                delivery.deliver(event);
                outbox.markProcessed(event);
            } catch (RuntimeException e) {
                JdbcOutbox.FailureResult result = outbox.failWithBackoff(event, "PUSH_DELIVERY_FAILED", MAX_ATTEMPTS, FIRST_BACKOFF);
                if (result == JdbcOutbox.FailureResult.CLAIM_LOST) {
                    continue;
                }
                boolean gaveUp = result == JdbcOutbox.FailureResult.GAVE_UP;
                if (gaveUp) {
                    delivery.failed(event);
                }
                log.warn("reminder event={} failed; gaveUp={}", event.id(), gaveUp);
            }
        }
        return events.size();
    }
}
