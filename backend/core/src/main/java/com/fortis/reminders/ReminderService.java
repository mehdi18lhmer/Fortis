package com.fortis.reminders;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.fortis.analysis.AnalysisRunResponse;
import com.fortis.common.outbox.JdbcOutbox;
import com.fortis.common.outbox.OutboxEvent;

/**
 * STEP A — Turns the Monitoring Engine's decisions into rows (ARCHITECTURE.md §18 step 7:
 * "Store the reminder and its outbox event in one transaction").
 *
 * Why reminder + outbox event in ONE transaction? The outbox event is what will make a future
 * notification worker deliver the reminder. If we saved the reminder but crashed before its event,
 * the user would never be reminded. If we saved the event but not the reminder, a reminder could
 * be sent that the database does not know about (and cannot be cancelled). Together = never one
 * without the other.
 *
 * @Transactional(propagation = MANDATORY): these methods REFUSE to run outside a transaction —
 * Spring throws if there is none. The caller (AnalysisService) opens one transaction for the whole
 * analysis result. MANDATORY turns "please remember to call this inside a transaction" into a rule
 * the code enforces.
 */
@Service
public class ReminderService {

    private final ReminderRepository reminders;
    private final JdbcOutbox outbox;
    private final ReminderSettings settings;
    private final Clock clock;

    public ReminderService(ReminderRepository reminders, JdbcOutbox outbox, ReminderSettings settings, Clock clock) {
        this.reminders = reminders;
        this.outbox = outbox;
        this.settings = settings;
        this.clock = clock;
    }

    /**
     * TODO (you) — STEP A2: queue one due reminder AND its outbox event (same transaction).
     *
     * Plan (every tool is a field of this class or a helper below):
     *   1. String kind = ReminderRepository.dbKind(candidate.kind());
     *      UUID subscriptionId = UUID.fromString(candidate.subscriptionId());
     *   2. Instant dueAt = dueAt(candidate.notifyOn(), zone);
     *   3. Optional<UUID> inserted = reminders.insertIfAbsent(userId, subscriptionId, kind,
     *          candidate.targetDate(), candidate.leadDays(), dueAt);
     *      If it is empty, the reminder ALREADY EXISTS (a rerun, or two workers at once):
     *      return false and add NO event. This is what makes a rerun harmless.
     *   4. UUID reminderId = inserted.get();
     *      UUID eventId = outbox.addReturningId(new OutboxEvent.New(
     *              "reminder-due:" + reminderId,                    // stable key
     *              OutboxEvent.EventTypes.REMINDER_DUE,
     *              reminderId,
     *              Map.of("reminderId", reminderId.toString(), "userId", userId.toString())));
     *      (Ids only in the payload — never the merchant name or amount.)
     *   5. reminders.linkOutboxEvent(userId, reminderId, eventId);
     *   6. return true.
     *
     * Test it with: ./mvnw test -Dtest=ReminderServiceIntegrationTest
     *
     * @return true if a new reminder was queued, false if it already existed
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean queueDue(UUID userId, AnalysisRunResponse.Candidate candidate, ZoneId zone) {
        // 1. Engine names -> database values.
        String kind = ReminderRepository.dbKind(candidate.kind());
        UUID subscriptionId = UUID.fromString(candidate.subscriptionId());

        // 2. Deliver at 09:00 in the user's time zone (or now, if that moment has passed).
        Instant dueAt = dueAt(candidate.notifyOn(), zone);

        // 3. Insert unless the same reminder already exists (ON CONFLICT DO NOTHING).
        Optional<UUID> inserted = reminders.insertIfAbsent(userId, subscriptionId, kind,
                candidate.targetDate(), candidate.leadDays(), dueAt);
        if (inserted.isEmpty()) {
            return false; // a rerun: the reminder and its event already exist, add nothing
        }

        // 4. The "to-do" for the future delivery worker. Ids only: no merchant name, no amount.
        UUID reminderId = inserted.get();
        UUID eventId = outbox.addReturningId(new OutboxEvent.New(
                "reminder-due:" + reminderId,
                OutboxEvent.EventTypes.REMINDER_DUE,
                reminderId,
                Map.of("reminderId", reminderId.toString(), "userId", userId.toString())));

        // 5. Remember which event will deliver this reminder.
        reminders.linkOutboxEvent(userId, reminderId, eventId);
        return true;
    }

    /**
     * Cancels a queued reminder the engine superseded (already done). A DELIVERED one cannot be
     * recalled, so only QUEUED ones are touched.
     *
     * @return true if a reminder was cancelled
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean cancelSuperseded(UUID userId, AnalysisRunResponse.Superseded superseded) {
        if (!"QUEUED".equals(superseded.deliveryStatus())) {
            return false;
        }
        return reminders.cancelQueued(userId, UUID.fromString(superseded.subscriptionId()),
                ReminderRepository.dbKind(superseded.kind()), superseded.targetDate(), superseded.leadDays(),
                clock.instant());
    }

    /**
     * When to deliver (already done): notifyOn at the configured local hour (09:00 by default) in
     * the user's time zone — nobody wants a reminder at 03:00. If that moment has already passed
     * (a catch-up), deliver now.
     */
    Instant dueAt(LocalDate notifyOn, ZoneId zone) {
        Instant planned = notifyOn.atTime(settings.notifyHour(), 0).atZone(zone).toInstant();
        Instant now = clock.instant();
        return planned.isBefore(now) ? now : planned;
    }
}
