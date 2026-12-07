package com.fortis.privacy;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import com.fortis.analysis.PolicyApprovals;
import com.fortis.common.security.CurrentUser;

/**
 * ARCHITECTURE.md §11.1:
 *   GET /v1/privacy/export  everything Fortis holds about the logged-in user, as one JSON document
 *                           (format "fortis-export-v1", see PrivacyExportRepository for what is in it
 *                           and what is withheld). 200, or 401 when not logged in.
 *   POST /v1/privacy/delete-request
 *                           erases the account and all its data at once (PrivacyService). Body
 *                           {"confirm": "DELETE_ALL_MY_DATA"} so it can never fire by accident (else 400).
 *                           200 {erasedAt, retained}: `retained` lists what Fortis cannot erase itself.
 *
 * The owner is always the logged-in user (CurrentUser); no request carries a user id. The answer is
 * never cached (no-store): it is personal data.
 */
@RestController
public class PrivacyController {

    private static final DateTimeFormatter FILE_DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(ZoneOffset.UTC);

    public static final String CONFIRMATION = "DELETE_ALL_MY_DATA";

    /** The user typed/tapped the explicit confirmation. */
    public record DeleteRequest(@NotNull @Pattern(regexp = CONFIRMATION) String confirm) {
    }

    private final PrivacyService privacy;
    private final PrivacyExportRepository exports;
    private final PolicyApprovals approvals;
    private final CurrentUser currentUser;
    private final Clock clock;

    public PrivacyController(PrivacyService privacy, PrivacyExportRepository exports, PolicyApprovals approvals,
                             CurrentUser currentUser, Clock clock) {
        this.privacy = privacy;
        this.exports = exports;
        this.approvals = approvals;
        this.currentUser = currentUser;
        this.clock = clock;
    }

    @GetMapping("/v1/privacy/export")
    @Transactional(readOnly = true)
    public ResponseEntity<String> export() {
        Instant now = clock.instant();
        String json = exports.export(currentUser.id(), now, List.copyOf(approvals.approvedVersions()));
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_JSON)
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"fortis-export-" + FILE_DAY.format(now) + ".json\"")
                .body(json);
    }

    @PostMapping("/v1/privacy/delete-request")
    public PrivacyService.Erasure deleteEverything(@Valid @RequestBody DeleteRequest request) {
        return privacy.erase(currentUser.id());
    }
    @DeleteMapping("/v1/me")
    public ResponseEntity<Void> deleteCurrentAccount() {
        privacy.erase(currentUser.id());
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

}
