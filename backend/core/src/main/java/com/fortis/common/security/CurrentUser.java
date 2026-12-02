package com.fortis.common.security;

import java.util.UUID;

import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

/**
 * STEP 2 — The ONLY place where the backend learns "which user is calling".
 *
 * ARCHITECTURE.md §5: "The user_id for data access comes from the verified principal […] — never
 * from a request field or LLM text." So no request body, query parameter or URL ever contains a
 * user id. Controllers call currentUser.id() and pass that id down to services and SQL.
 *
 * How it works: after Spring Security checked the password (SecurityConfig), it stores an
 * Authentication object in the SecurityContext. The Authentication's NAME is the username, and
 * our usernames ARE the user UUIDs (see DevUserConfig).
 */
@Component
public class CurrentUser {

    public UUID id() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated() || auth instanceof AnonymousAuthenticationToken) {
            throw new AuthenticationCredentialsNotFoundException("No logged-in user");
        }
        try {
            UUID id = UUID.fromString(auth.getName());
            if (id.toString().equalsIgnoreCase(auth.getName())) {
                return id;
            }
        } catch (IllegalArgumentException ex) {
            throw new AuthenticationCredentialsNotFoundException("Invalid Fortis principal", ex);
        }
        throw new AuthenticationCredentialsNotFoundException("Invalid Fortis principal");
    }
}
