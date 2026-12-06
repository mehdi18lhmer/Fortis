package com.fortis.reminders;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import com.fortis.common.security.CurrentUser;

@RestController
public class ReminderPreferenceController {

    private final ReminderPreferenceRepository preferences;
    private final CurrentUser currentUser;

    public ReminderPreferenceController(ReminderPreferenceRepository preferences, CurrentUser currentUser) {
        this.preferences = preferences;
        this.currentUser = currentUser;
    }

    public record ReminderPreferenceResponse(int renewalLeadDays) {
    }

    public record UpdateReminderPreferenceRequest(@Min(1) @Max(7) int renewalLeadDays) {
        public UpdateReminderPreferenceRequest {
            if (renewalLeadDays != 1 && renewalLeadDays != 3 && renewalLeadDays != 7) {
                throw new IllegalArgumentException("renewalLeadDays must be 1, 3, or 7");
            }
        }
    }

    @GetMapping("/v1/reminder-preferences")
    public ReminderPreferenceResponse get() {
        return new ReminderPreferenceResponse(preferences.get(currentUser.id()).renewalLeadDays());
    }

    @PutMapping("/v1/reminder-preferences")
    public ReminderPreferenceResponse update(@Valid @RequestBody UpdateReminderPreferenceRequest request) {
        return new ReminderPreferenceResponse(
                preferences.update(currentUser.id(), request.renewalLeadDays()).renewalLeadDays());
    }
}
