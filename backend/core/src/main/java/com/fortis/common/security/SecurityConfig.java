package com.fortis.common.security;

import java.net.URI;
import java.time.Duration;
import java.util.List;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.SupplierJwtDecoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.client.RestTemplate;

@Configuration
public class SecurityConfig {

    @Bean
    @Profile("!oidc")
    SecurityFilterChain basicSecurity(HttpSecurity http) throws Exception {
        configureApi(http);
        return http.httpBasic(Customizer.withDefaults()).build();
    }

    @Bean
    @Profile("oidc")
    SecurityFilterChain oidcSecurity(HttpSecurity http, JwtDecoder decoder) throws Exception {
        configureApi(http);
        return http.oauth2ResourceServer(resource -> resource.jwt(jwt -> jwt.decoder(decoder))).build();
    }

    @Bean
    @Profile("oidc")
    RestTemplate oidcProviderHttp() {
        var requests = new SimpleClientHttpRequestFactory();
        requests.setConnectTimeout(Duration.ofSeconds(5));
        requests.setReadTimeout(Duration.ofSeconds(5));
        return new RestTemplate(requests);
    }

    @Bean
    @Profile("oidc")
    JwtDecoder oidcDecoder(@Value("${fortis.oidc.issuer}") String issuer,
            @Value("${fortis.oidc.audience}") String audience,
            @Qualifier("oidcProviderHttp") RestTemplate providerHttp) {
        URI issuerUri = URI.create(issuer);
        if (!"https".equals(issuerUri.getScheme()) || issuerUri.getHost() == null
                || issuerUri.getUserInfo() != null || issuerUri.getFragment() != null
                || issuerUri.getQuery() != null || audience.isBlank()) {
            throw new IllegalArgumentException("Configure an HTTPS OIDC issuer and a dedicated Fortis API audience");
        }

        OAuth2TokenValidator<Jwt> audienceValidator = new JwtClaimValidator<List<String>>(
                "aud", audiences -> audiences != null && audiences.contains(audience));
        OAuth2TokenValidator<Jwt> subjectValidator = new JwtClaimValidator<String>(
                "sub", subject -> subject != null && !subject.isBlank() && subject.length() <= 255);
        OAuth2TokenValidator<Jwt> expiryValidator = new JwtClaimValidator<Object>("exp", expiry -> expiry != null);

        return new SupplierJwtDecoder(() -> {
            NimbusJwtDecoder decoder = NimbusJwtDecoder.withIssuerLocation(issuer)
                    .restOperations(providerHttp).build();
            decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                    JwtValidators.createDefaultWithIssuer(issuer), audienceValidator, subjectValidator, expiryValidator));
            return decoder;
        });
    }

    private void configureApi(HttpSecurity http) {
        http.authorizeHttpRequests(auth -> auth
                        .requestMatchers("/ping", "/actuator/health", "/error").permitAll()
                        // Google's browser redirect carries no Fortis login: the single-use OAuth state
                        // (ConnectionService.callback) identifies the user instead.
                        .requestMatchers(org.springframework.http.HttpMethod.GET, "/v1/connections/email/callback").permitAll()
                        .anyRequest().authenticated())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(csrf -> csrf.disable());
    }
}
