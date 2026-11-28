package com.fortis.common;

import java.time.Clock;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * STEP 3 — One shared clock for the whole app (ARCHITECTURE.md §5: common/ holds clocks).
 *
 * Why not just call Instant.now() everywhere?
 *   Because tests could never control "now". With a Clock bean, the app uses the real UTC clock,
 *   and a test can pass a fixed clock (Clock.fixed(...)) to check exact times.
 *
 * @Configuration = "this class creates beans". @Bean = "the object this method returns is a bean":
 * Spring creates it once and gives it to every class that asks for a Clock in its constructor.
 */
@Configuration
public class ClockConfig {

    @Bean // @Bean methods don't need to be public; Spring calls them itself.
    Clock clock() {
        // Always UTC on the server; user time zones are handled separately (ARCHITECTURE.md §6).
        return Clock.systemUTC();
    }
}
