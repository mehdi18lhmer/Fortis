package com.fortis.common.security;

import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.ApplicationListener;
import org.springframework.context.PayloadApplicationEvent;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;

import com.fortis.privacy.AccountErased;

/**
 * STEP 2 — The ONE fixture user for local development (ARCHITECTURE.md §18 step 2).
 *
 * @Profile("dev & !oidc") = these beans exist ONLY when the app runs with the "dev" profile:
 *   ./mvnw spring-boot:run -Dspring-boot.run.profiles=dev
 * In any other profile there is no fixture user, so nobody can log in with it in production.
 *
 * Two things are created:
 *   1. a UserDetailsService that knows one username + password (Spring Security asks it on login);
 *   2. the matching row in the PostgreSQL "users" table, because every user-owned table has a
 *      foreign key to users(id) — a receipt cannot be saved for a user that does not exist.
 *
 * The USERNAME is the user's UUID. That is how CurrentUser turns "who is logged in" into the
 * user_id used in every SQL query.
 */
@Configuration
@Profile("dev & !oidc")
public class DevUserConfig {

    /** Fixed id, so the same dev user (and their data) comes back after every restart. */
    public static final UUID DEV_USER_ID = UUID.fromString("00000000-0000-4000-8000-00000000d0e5");

    @Bean
    UserDetailsService devUsers(@Value("${fortis.dev-user.password}") String password) {
        if (password == null || password.length() < 12) {
            // Fail at startup, loudly, instead of running with a weak or empty password.
            throw new IllegalStateException(
                    "Set FORTIS_DEV_PASSWORD (12+ characters) in the repository-root .env to use the dev profile.");
        }
        // The delegating encoder stores "{bcrypt}$2a$..." — a slow, salted hash. We never keep
        // the plain password, not even in memory.
        PasswordEncoder encoder = PasswordEncoderFactories.createDelegatingPasswordEncoder();
        return new InMemoryUserDetailsManager(User.withUsername(DEV_USER_ID.toString())
                .password(encoder.encode(password))
                .roles("USER")
                .build());
    }

    /** Runs once after startup: makes sure the dev user's row exists (does nothing if it does). */
    @Bean
    ApplicationRunner createDevUserRow(JdbcClient jdbc) {
        return args -> ensureDevUserRow(jdbc);
    }

    /**
     * "Delete my data" erases the dev user's row too; give the developer login a fresh, empty
     * account right away instead of failing until the next restart.
     */
    @Bean
    ApplicationListener<PayloadApplicationEvent<AccountErased>> recreateErasedDevUser(JdbcClient jdbc) {
        return event -> {
            if (DEV_USER_ID.equals(event.getPayload().userId())) {
                ensureDevUserRow(jdbc);
            }
        };
    }

    private static void ensureDevUserRow(JdbcClient jdbc) {
        jdbc.sql("""
                        INSERT INTO users (id, identity_ref, locale, timezone, default_currency)
                        VALUES (:id, 'dev-fixture', 'en', 'Africa/Casablanca', 'MAD')
                        ON CONFLICT (id) DO NOTHING
                        """)
                .param("id", DEV_USER_ID)
                .update();
    }
}
