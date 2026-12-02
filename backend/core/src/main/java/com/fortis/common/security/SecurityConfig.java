package com.fortis.common.security;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;

/**
 * STEP 2 — Who may call which URL (ARCHITECTURE.md §5, §11.3, §20).
 *
 * Spring Security puts a chain of FILTERS in front of every controller. A filter runs before
 * your controller method. Here the chain:
 *   1. reads the "Authorization" header (HTTP Basic for now: "Basic base64(username:password)"),
 *   2. checks the username/password against a UserDetailsService (see DevUserConfig),
 *   3. if OK, stores the logged-in user in the SecurityContext (CurrentUser reads it from there),
 *   4. if not OK, answers 401 Unauthorized and the controller NEVER runs.
 *
 * TEMPORARY: HTTP Basic with ONE fixture user is the "single test user / server-validated auth
 * fixture" from §18 step 2. It is NOT the final login. ARCHITECTURE.md §20 says: use a
 * well-supported identity flow later (for example OAuth2/OIDC tokens -> "Authorization: Bearer").
 * Because every controller gets the user only through CurrentUser, swapping the login method
 * later changes this file and DevUserConfig, not the business code.
 */
@Configuration
public class SecurityConfig {

    @Bean
    SecurityFilterChain apiSecurity(HttpSecurity http) throws Exception {
        http
                .authorizeHttpRequests(auth -> auth
                        // Public: the health checks only. They never return user data.
                        .requestMatchers("/ping", "/actuator/health", "/error").permitAll()
                        // Everything else needs a logged-in user. "Deny by default" is safer
                        // than listing the private URLs: a new endpoint is private automatically.
                        .anyRequest().authenticated())
                .httpBasic(Customizer.withDefaults())
                // STATELESS: no server session and no cookie. The app sends its credentials on
                // every request. Because no cookie is used, a browser cannot be tricked into
                // sending them, so CSRF protection (which defends cookies) is not needed here.
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(csrf -> csrf.disable());
        return http.build();
    }
}
