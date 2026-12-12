package com.fortis.reminders;

import java.time.Clock;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class ReminderPreferenceRepository {

    private static final List<Integer> ALLOWED_LEAD_DAYS = List.of(1, 3, 7);

    private final JdbcClient jdbc;
    private final ReminderSettings defaults;
    private final Clock clock;

    public ReminderPreferenceRepository(JdbcClient jdbc, ReminderSettings defaults, Clock clock) {
        this.jdbc = jdbc;
        this.defaults = defaults;
        this.clock = clock;
    }

    public record Preference(int renewalLeadDays) {
    }

    public Preference get(UUID userId) {
        return configured(userId)
                .map(Preference::new)
                .orElseGet(() -> new Preference(defaults.renewalLeadDays().getFirst()));
    }

    public Optional<Integer> configured(UUID userId) {
        return jdbc.sql("SELECT renewal_lead_days FROM user_reminder_preferences WHERE user_id = :userId")
                .param("userId", userId)
                .query(Integer.class)
                .optional();
    }

    @Transactional
    public Preference update(UUID userId, int leadDays) {
        if (!ALLOWED_LEAD_DAYS.contains(leadDays)) {
            throw new IllegalArgumentException("Reminder lead days must be 1, 3, or 7");
        }
        jdbc.sql("""
                        INSERT INTO user_reminder_preferences (user_id, renewal_lead_days, updated_at)
                        VALUES (:userId, :leadDays, :now)
                        ON CONFLICT (user_id) DO UPDATE
                           SET renewal_lead_days = EXCLUDED.renewal_lead_days,
                               updated_at = EXCLUDED.updated_at
                        """)
                .param("userId", userId)
                .param("leadDays", leadDays)
                .param("now", clock.instant().atOffset(ZoneOffset.UTC))
                .update();
        jdbc.sql("""
                        UPDATE reminders r
                           SET state = 'CANCELLED', updated_at = :now
                         WHERE r.user_id = :userId AND r.kind = 'RENEWAL' AND r.state = 'QUEUED'
                           AND r.lead_days <> :leadDays
                        """)
                .param("now", clock.instant().atOffset(ZoneOffset.UTC))
                .param("userId", userId)
                .param("leadDays", leadDays)
                .update();
        jdbc.sql("""
                        UPDATE outbox_events o
                           SET processed_at = :now, error_status = 'REMINDER_CANCELLED', claim_token = NULL
                          FROM reminders r
                         WHERE r.outbox_event_id = o.id AND r.user_id = :userId
                           AND r.kind = 'RENEWAL' AND r.state = 'CANCELLED'
                           AND r.lead_days <> :leadDays AND o.processed_at IS NULL
                        """)
                .param("now", clock.instant().atOffset(ZoneOffset.UTC))
                .param("userId", userId)
                .param("leadDays", leadDays)
                .update();
        return new Preference(leadDays);
    }
}
