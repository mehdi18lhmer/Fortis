package com.fortis.common.security;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;

/**
 * STEP 2 — Outside the "dev" profile there are NO users yet, so nobody can log in.
 *
 * Why this file exists: if the app has no UserDetailsService at all, Spring Boot creates a
 * default user called "user" with a random password printed in the log. That user is not a
 * Fortis user (its name is not a UUID) and must not exist. An EMPTY user list closes that door
 * until the real identity flow arrives (ARCHITECTURE.md §20).
 */
@Configuration
@Profile("!dev")
public class NoLoginUsersConfig {

    @Bean
    UserDetailsService noUsers() {
        return new InMemoryUserDetailsManager();
    }
}
