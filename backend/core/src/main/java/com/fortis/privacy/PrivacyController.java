package com.fortis.privacy;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.RestController;

import com.fortis.common.security.CurrentUser;

/** Authenticated, user-scoped data deletion; the owner is always taken from the principal. */
@RestController
public class PrivacyController {

    private final PrivacyService privacy;
    private final CurrentUser currentUser;

    public PrivacyController(PrivacyService privacy, CurrentUser currentUser) {
        this.privacy = privacy;
        this.currentUser = currentUser;
    }

    @PostMapping("/v1/privacy/delete-request")
    public ResponseEntity<Void> deleteAccountData() {
        privacy.deleteAccountData(currentUser.id());
        return ResponseEntity.noContent().build();
    }

    /** Architecture contract alias: the authenticated principal alone determines the target. */
    @DeleteMapping("/v1/me")
    public ResponseEntity<Void> deleteCurrentAccount() {
        privacy.deleteAccountData(currentUser.id());
        return ResponseEntity.noContent().build();
    }
}
