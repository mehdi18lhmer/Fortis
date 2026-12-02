package com.fortis.reminders;

import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * STEP A — The reminder settings sent to the Monitoring Engine (fortis.reminders.* properties).
 *
 * TEMPORARY (ARCHITECTURE.md §20): the same defaults for every user. When users can choose their
 * own lead days, this becomes a per-user lookup and preferenceVersion records which version of
 * their choice produced a reminder.
 *
 * Estimated dates never produce reminders (allowEstimatedDates = false): we only remind about a
 * date written on a receipt or given by the user (§8.3 "Do not send an alert if date is unknown").
 */
@Component
public class ReminderSettings {

    private final String preferenceVersion;
    private final List<Integer> renewalLeadDays;
    private final List<Integer> trialLeadDays;
    private final int notifyHour;

    public ReminderSettings(
            @Value("${fortis.reminders.preference-version:defaults-v1}") String preferenceVersion,
            @Value("${fortis.reminders.renewal-lead-days:7,1}") List<Integer> renewalLeadDays,
            @Value("${fortis.reminders.trial-lead-days:3,1}") List<Integer> trialLeadDays,
            @Value("${fortis.reminders.notify-hour:9}") int notifyHour) {
        this.preferenceVersion = preferenceVersion;
        // Longest first, as the engine stores them; no duplicates (the engine refuses them).
        this.renewalLeadDays = renewalLeadDays.stream().distinct().sorted((a, b) -> b - a).toList();
        this.trialLeadDays = trialLeadDays.stream().distinct().sorted((a, b) -> b - a).toList();
        if (notifyHour < 0 || notifyHour > 23) {
            throw new IllegalArgumentException("fortis.reminders.notify-hour must be 0-23");
        }
        this.notifyHour = notifyHour;
    }

    public String preferenceVersion() {
        return preferenceVersion;
    }

    public List<Integer> renewalLeadDays() {
        return renewalLeadDays;
    }

    public List<Integer> trialLeadDays() {
        return trialLeadDays;
    }

    /** Local hour (user's time zone) at which a due reminder should be delivered. */
    public int notifyHour() {
        return notifyHour;
    }
}
