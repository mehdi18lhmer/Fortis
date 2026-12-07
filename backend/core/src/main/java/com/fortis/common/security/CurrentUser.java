package com.fortis.common.security;

import java.util.UUID;

import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;

import com.fortis.identity.OidcAccounts;

/** Resolves the authenticated principal to the internal Fortis user ID. */
@Component
public class CurrentUser {

    private final OidcAccounts accounts;

    public CurrentUser(OidcAccounts accounts) {
        this.accounts = accounts;
    }

    public UUID id() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated() || auth instanceof AnonymousAuthenticationToken) {
            throw new AuthenticationCredentialsNotFoundException("No logged-in user");
        }
        if (auth instanceof JwtAuthenticationToken bearer) {
            return accounts.requireActive(bearer.getToken());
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
