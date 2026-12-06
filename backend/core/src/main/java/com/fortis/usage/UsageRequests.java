package com.fortis.usage;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

public final class UsageRequests {
    private UsageRequests() {}
    public record App(
            @NotBlank @Pattern(regexp="[A-Za-z0-9._:-]{1,128}") String serviceId,
            @NotNull UUID subscriptionId) {}
    public record Register(
            @NotNull @Pattern(regexp="ANDROID") String platform,
            @NotBlank @Size(max=64) String timeZone,
            @NotNull LocalDate monitoringStartedOn,
            @NotNull @Size(min=1,max=100) List<@NotNull @Valid App> apps) {}
    public record Event(
            @NotBlank @Pattern(regexp="[A-Za-z0-9._:-]{1,128}") String eventId,
            @NotBlank @Pattern(regexp="[A-Za-z0-9._:-]{1,128}") String serviceId,
            @NotNull LocalDate day,
            @tools.jackson.databind.annotation.JsonDeserialize(using=UsageSecondsDeserializer.class)
            @NotNull @Min(0) @Max(86400) Integer observedSeconds,
            @NotNull @Pattern(regexp="FULL_DAY|PARTIAL_DAY") String dayCoverage) {}
    public record Batch(@NotNull UUID deviceId,
            @NotNull @Size(min=1,max=1000) List<@NotNull @Valid Event> events) {}
}
