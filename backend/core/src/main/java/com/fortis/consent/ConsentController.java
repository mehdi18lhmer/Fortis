package com.fortis.consent;

import java.util.List;
import java.util.UUID;

import jakarta.validation.Valid;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.fortis.common.security.CurrentUser;

/**
 * ARCHITECTURE.md §11.1:
 *   POST   /v1/consents       grant: 201 Created (new), 200 OK (the same consent was already active),
 *                             400 invalid, 409 outdated consent text
 *   DELETE /v1/consents/{id}  revoke: 204 No Content (also when already revoked), 404 if not this user's
 *   GET    /v1/consents       the current consent-text version + the user's consents (active and revoked).
 *                             Not in the §11.1 table before: the app needs it to know which consent ids
 *                             it can revoke and which text version to show.
 *
 * The owner is always the logged-in user (CurrentUser); no request carries a user id.
 */
@RestController
public class ConsentController {

    private final ConsentService consents;
    private final CurrentUser currentUser;

    public ConsentController(ConsentService consents, CurrentUser currentUser) {
        this.consents = consents;
        this.currentUser = currentUser;
    }

    /** @param policyVersion the consent text version the app must show before asking */
    public record ConsentList(String policyVersion, List<ConsentView> consents) {
    }

    @PostMapping("/v1/consents")
    public ResponseEntity<ConsentView> grant(@Valid @RequestBody ConsentRequest request) {
        ConsentService.Grant grant = consents.grant(currentUser.id(), request);
        return ResponseEntity.status(grant.created() ? HttpStatus.CREATED : HttpStatus.OK).body(grant.consent());
    }

    @DeleteMapping("/v1/consents/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void revoke(@PathVariable UUID id) {
        consents.revoke(currentUser.id(), id);
    }

    @GetMapping("/v1/consents")
    public ConsentList list() {
        return new ConsentList(consents.currentPolicyVersion(), consents.list(currentUser.id()));
    }
}
