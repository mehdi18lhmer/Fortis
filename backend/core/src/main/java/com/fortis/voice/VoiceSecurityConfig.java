package com.fortis.voice;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;

/**
 * The security chain for Vapi's custom-LLM endpoint only (ADR 0010).
 *
 * Vapi's servers call it with {@code Authorization: Bearer <VAPI_CUSTOM_LLM_SECRET>}. In the main chain that
 * header would be read as a user's login token and refused. Here there is no login: VapiController checks the
 * Vapi secret (constant-time) and the one-call voice token itself, before doing anything.
 * It comes first, and matches only /v1/voice/vapi/**; every other path keeps the main chain (SecurityConfig).
 */
@Configuration
public class VoiceSecurityConfig {

    @Bean
    @Order(Ordered.HIGHEST_PRECEDENCE)
    SecurityFilterChain vapiSecurity(HttpSecurity http) throws Exception {
        return http.securityMatcher("/v1/voice/vapi", "/v1/voice/vapi/**")
                .authorizeHttpRequests(auth -> auth.anyRequest().permitAll())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(csrf -> csrf.disable())
                .requestCache(cache -> cache.disable())
                .build();
    }
}
