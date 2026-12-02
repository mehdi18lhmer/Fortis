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

    /**
     * TODO (you) — STEP 2: return the id of the logged-in user.
     *
     * Plan:
     *   1. Authentication auth = SecurityContextHolder.getContext().getAuthentication();
     *   2. Refuse when nobody is really logged in — throw
     *      new AuthenticationCredentialsNotFoundException("No logged-in user") if:
     *        auth == null                                  (no login at all)
     *        || !auth.isAuthenticated()                    (login attempt, password not checked)
     *        || auth instanceof AnonymousAuthenticationToken  (Spring's "anonymous" placeholder)
     *   3. The username IS the user's UUID: return UUID.fromString(auth.getName());
     *      But UUID.fromString throws IllegalArgumentException for "admin" — catch it and throw
     *      AuthenticationCredentialsNotFoundException instead: a principal that is not a Fortis
     *      user must never get any data.
     *
     * Why an AuthenticationException? Spring Security turns it into 401 Unauthorized for us.
     *
     * Test it with: ./mvnw test -Dtest=CurrentUserTest
     *
     * @throws AuthenticationCredentialsNotFoundException if nobody is logged in, or if the
     *         username is not a UUID
     */
    public UUID id() {
        throw new UnsupportedOperationException("TODO step 2: implement CurrentUser.id");
    }
}
