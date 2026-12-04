package com.fortis.common.security;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.time.Clock;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

class OidcDiscoveryTest {

    private static final String ISSUER = "https://fortis-test.eu.auth0.com/";

    @ParameterizedTest
    @ValueSource(strings = {
            "http://fortis-test.eu.auth0.com/",
            "https://fortis-test.eu.auth0.com:8443/",
            "https://fortis-test.eu.auth0.com/alternate",
            "https://fortis-test.eu.auth0.com/%2f",
            "https://fortis-test.eu.auth0.com//",
            "https://fortis-test.eu.auth0.com/?redirect=/",
            "https://name@fortis-test.eu.auth0.com/",
            "https://fortis-test.eu.auth0.com.example/",
            "https://login.example.com/",
            "https://attacker.example.com/",
            "https://127.0.0.1/"
    })
    void rejectsUntrustedIssuerConfigurationBeforeMakingARequest(String issuer) {
        var http = new RestTemplate();
        MockRestServiceServer.bindTo(http).build();

        assertThatThrownBy(() -> decoder(issuer, http))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Custom domains are unsupported");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            """
            {"issuer":"https://fortis-test.eu.auth0.com","jwks_uri":"https://fortis-test.eu.auth0.com/.well-known/jwks.json"}
            """,
            """
            {"issuer":"https://other.eu.auth0.com/","jwks_uri":"https://fortis-test.eu.auth0.com/.well-known/jwks.json"}
            """,
            """
            {"issuer":"https://fortis-test.eu.auth0.com/","jwks_uri":"https://other.eu.auth0.com/.well-known/jwks.json"}
            """,
            """
            {"issuer":"https://fortis-test.eu.auth0.com/","jwks_uri":"https://fortis-test.eu.auth0.com/other-keys"}
            """
    })
    void rejectsMismatchedDiscoveryBeforeLoadingKeys(String metadata) {
        var http = new RestTemplate();
        var server = MockRestServiceServer.bindTo(http).build();
        server.expect(requestTo(ISSUER + ".well-known/openid-configuration"))
                .andRespond(withSuccess(metadata, MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> decoder(ISSUER, http))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("Auth0 discovery");
        server.verify();
    }

    private void decoder(String issuer, RestTemplate http) {
        new SecurityConfig().oidcDecoder(issuer, "https://api.fortis.example", "fortis-native", http, Clock.systemUTC());
    }
}
