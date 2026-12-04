package com.fortis.identity;

import java.time.Instant;
import java.util.List;

import org.springframework.context.annotation.Profile;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import com.fasterxml.jackson.annotation.JsonUnwrapped;

@RestController
@Profile("oidc")
public class OidcSessionController {

    private final OidcAccounts accounts;

    public OidcSessionController(OidcAccounts accounts) {
        this.accounts = accounts;
    }

    public record Session(@JsonUnwrapped ProfileService.Profile profile, String issuer, List<String> audience,
            Instant expiresAt) {
    }

    @PostMapping("/v1/auth/session")
    public Session open(@AuthenticationPrincipal Jwt accessToken) {
        var profile = accounts.open(accessToken);
        return new Session(profile, accessToken.getClaimAsString("iss"), accessToken.getAudience(),
                accessToken.getExpiresAt());
    }
}
