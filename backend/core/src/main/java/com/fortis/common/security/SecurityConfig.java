package com.fortis.common.security;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtTypeValidator;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.MappedJwtClaimSetConverter;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.client.RestTemplate;

import com.fasterxml.jackson.annotation.JsonProperty;

@Configuration
public class SecurityConfig {

    private static final String CONNECTION_STRATEGY_CLAIM = "https://fortis.app/connection_strategy";
    private static final String EMAIL_VERIFIED_CLAIM = "https://fortis.app/email_verified";

    @Bean
    @Profile("!oidc")
    SecurityFilterChain basicSecurity(HttpSecurity http) throws Exception {
        configureApi(http);
        return http.httpBasic(Customizer.withDefaults()).build();
    }

    @Bean
    @Profile("oidc")
    SecurityFilterChain oidcSecurity(HttpSecurity http, @Qualifier("oidcDecoder") JwtDecoder decoder) throws Exception {
        configureApi(http);
        return http.oauth2ResourceServer(resource -> resource.jwt(jwt -> jwt.decoder(decoder))).build();
    }

    @Bean
    @Profile("oidc")
    RestTemplate oidcProviderHttp() {
        var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
                .followRedirects(HttpClient.Redirect.NEVER).build();
        var requests = new JdkClientHttpRequestFactory(client);
        requests.setReadTimeout(Duration.ofSeconds(5));
        return new RestTemplate(requests);
    }

    @Bean
    @Profile("oidc")
    JwtDecoder oidcDecoder(@Value("${fortis.oidc.issuer}") String configuredIssuer,
            @Value("${fortis.oidc.audience}") String audience,
            @Value("${fortis.oidc.client-id}") String clientId,
            @Qualifier("oidcProviderHttp") RestTemplate providerHttp, Clock clock) {
        String issuer = canonicalAuth0Issuer(configuredIssuer);
        if (audience.isBlank() || clientId.isBlank() || audience.equals(clientId)) {
            throw new IllegalArgumentException("Configure a dedicated Fortis API audience and the Auth0 native client ID");
        }

        String jwksUri = issuer + ".well-known/jwks.json";
        var discovery = providerHttp.getForEntity(URI.create(issuer + ".well-known/openid-configuration"),
                ProviderMetadata.class);
        ProviderMetadata metadata = discovery.getBody();
        if (!discovery.getStatusCode().isSameCodeAs(HttpStatus.OK)
                || metadata == null || !issuer.equals(metadata.issuer()) || !jwksUri.equals(metadata.jwksUri())) {
            throw new IllegalStateException("Auth0 discovery must match the configured issuer and same-tenant JWKS URL");
        }

        var tokenType = JwtTypeValidator.jwt();
        tokenType.setAllowEmpty(false);
        OAuth2TokenValidator<Jwt> audienceValidator = new JwtClaimValidator<List<String>>(
                "aud", audiences -> audiences != null && audiences.contains(audience));
        OAuth2TokenValidator<Jwt> partyValidator = new JwtClaimValidator<String>("azp", clientId::equals);
        OAuth2TokenValidator<Jwt> subjectValidator = new JwtClaimValidator<String>("sub",
                subject -> subject != null && !subject.isBlank() && subject.length() <= 255
                        && !subject.endsWith("@clients"));
        OAuth2TokenValidator<Jwt> authenticationMethodValidator = jwt -> {
            Object strategy = jwt.getClaims().get(CONNECTION_STRATEGY_CLAIM);
            Object emailVerified = jwt.getClaims().get(EMAIL_VERIFIED_CLAIM);
            boolean supportedStrategy = "auth0".equals(strategy) || "google-oauth2".equals(strategy);
            boolean validVerification = emailVerified instanceof Boolean
                    && (!"auth0".equals(strategy) || Boolean.TRUE.equals(emailVerified));
            if (supportedStrategy && validVerification) {
                return OAuth2TokenValidatorResult.success();
            }
            return OAuth2TokenValidatorResult.failure(
                    new OAuth2Error("invalid_token", "Required Fortis authentication claims are missing or invalid",
                            null));
        };
        OAuth2TokenValidator<Jwt> issuedAtValidator = new JwtClaimValidator<Instant>("iat",
                issuedAt -> issuedAt != null && !issuedAt.isAfter(clock.instant().plusSeconds(60)));

        // Discovery runs once at startup. Nimbus caches keys and refreshes them for rotation.
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(jwksUri).jwsAlgorithm(SignatureAlgorithm.RS256)
                .restOperations(providerHttp).build();
        var claimsConverter = MappedJwtClaimSetConverter.withDefaults(Map.of());
        decoder.setClaimSetConverter(claims -> {
            // Validate the raw issuer and required claims before Spring coerces them or supplies an iat.
            if (!issuer.equals(claims.get("iss")) || !(claims.get("sub") instanceof String)
                    || claims.get("iat") == null || claims.get("exp") == null) {
                throw new BadJwtException("The access token is missing required claims or its issuer does not match");
            }
            return claimsConverter.convert(claims);
        });
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(JwtValidators.createDefaultWithIssuer(issuer),
                tokenType, audienceValidator, partyValidator, subjectValidator, authenticationMethodValidator,
                issuedAtValidator));
        return decoder;
    }

    private static String canonicalAuth0Issuer(String configured) {
        URI uri = URI.create(configured);
        String host = uri.getHost();
        if (!"https".equalsIgnoreCase(uri.getScheme()) || host == null || !host.equals(uri.getRawAuthority())
                || uri.getRawQuery() != null || uri.getRawFragment() != null
                || !(uri.getRawPath().isEmpty() || "/".equals(uri.getRawPath()))
                || !host.toLowerCase(Locale.ROOT).matches("(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.)+auth0\\.com")) {
            throw new IllegalArgumentException(
                    "Set FORTIS_OIDC_ISSUER to the HTTPS root of a *.auth0.com tenant. Custom domains are unsupported.");
        }
        return "https://" + host.toLowerCase(Locale.ROOT) + "/";
    }

    private record ProviderMetadata(String issuer, @JsonProperty("jwks_uri") String jwksUri) {
    }

    private void configureApi(HttpSecurity http) {
        http.authorizeHttpRequests(auth -> auth
                        .requestMatchers("/ping", "/actuator/health", "/error").permitAll()
                        // Provider redirects carry no Fortis login: the single-use OAuth state identifies the user.
                        .requestMatchers(org.springframework.http.HttpMethod.GET,
                                "/v1/connections/email/callback", "/v1/connections/outlook/callback").permitAll()
                        // The inbound-email endpoint verifies a short-lived HMAC signature itself.
                        .requestMatchers(org.springframework.http.HttpMethod.POST,
                                "/v1/webhooks/forwarded-email").permitAll()
                        .anyRequest().authenticated())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(csrf -> csrf.disable());
    }
}
