package com.fortis.identity;

import org.springframework.context.annotation.Profile;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;


@RestController
@Profile("oidc")
public class OidcSessionController {

    private final OidcAccounts accounts;
    private final ProfileService profiles;

    public OidcSessionController(OidcAccounts accounts, ProfileService profiles) {
        this.accounts = accounts;
        this.profiles = profiles;
    }

    @PostMapping("/v1/auth/session")
    public ProfileService.Profile open(@AuthenticationPrincipal Jwt accessToken) {
        return profiles.get(accounts.open(accessToken));
    }
}
