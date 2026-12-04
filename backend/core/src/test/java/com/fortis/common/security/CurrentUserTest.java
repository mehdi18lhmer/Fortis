package com.fortis.common.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;

import com.fortis.identity.OidcAccounts;

/**
 * STEP 2 — Unit test for your TODO in CurrentUser.id().
 * Run only this class: ./mvnw test -Dtest=CurrentUserTest
 *
 * Each test puts an Authentication in the SecurityContext by hand — exactly what Spring
 * Security does after a successful login — and checks what CurrentUser answers.
 */
class CurrentUserTest {

    private final CurrentUser currentUser = new CurrentUser(mock(OidcAccounts.class));

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext(); // never leak a login into the next test
    }

    private static void loginAs(String username) {
        // The 3-argument constructor creates an AUTHENTICATED token (password already checked).
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(username, null, AuthorityUtils.createAuthorityList("ROLE_USER")));
    }

    @Test
    void returnsTheUuidOfTheLoggedInUser() {
        UUID id = UUID.randomUUID();
        loginAs(id.toString());
        assertThat(currentUser.id()).isEqualTo(id);
    }

    @Test
    void nobodyLoggedInIsRefused() {
        assertThatThrownBy(currentUser::id).isInstanceOf(AuthenticationCredentialsNotFoundException.class);
    }

    @Test
    void anonymousIsRefused() {
        SecurityContextHolder.getContext().setAuthentication(new AnonymousAuthenticationToken(
                "key", "anonymousUser", AuthorityUtils.createAuthorityList("ROLE_ANONYMOUS")));
        assertThatThrownBy(currentUser::id).isInstanceOf(AuthenticationCredentialsNotFoundException.class);
    }

    @Test
    void notYetAuthenticatedIsRefused() {
        // The 2-argument constructor = "login attempt, password NOT checked yet".
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(UUID.randomUUID().toString(), "password"));
        assertThatThrownBy(currentUser::id).isInstanceOf(AuthenticationCredentialsNotFoundException.class);
    }

    @Test
    void aUsernameThatIsNotAUuidIsRefused() {
        for (String name : List.of("admin", "user", "", "00000000-0000-4000-8000")) {
            loginAs(name);
            assertThatThrownBy(currentUser::id).as(name).isInstanceOf(AuthenticationCredentialsNotFoundException.class);
        }
    }
}
