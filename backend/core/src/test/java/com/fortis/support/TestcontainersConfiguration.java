package com.fortis.support;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * A real PostgreSQL 17 for the tests, started in Docker by Testcontainers.
 *
 * Why not an in-memory database like H2? Our schema uses PostgreSQL features (JSONB, partial
 * unique indexes, ON CONFLICT, FOR UPDATE SKIP LOCKED). A fake database would not prove they work.
 *
 * @ServiceConnection: Spring Boot reads the container's URL/user/password and points the app's
 * DataSource at it — no properties to write. Flyway then applies database/migrations to it, so
 * every test run also checks that the migrations still work.
 *
 * The container is created once and reused by every test class that uses the same Spring context
 * (see IntegrationTest), so it starts only once per test run.
 */
@TestConfiguration(proxyBeanMethods = false)
public class TestcontainersConfiguration {

    @Bean
    @ServiceConnection
    @ConditionalOnProperty(name = "fortis.tests.external-postgres", havingValue = "false", matchIfMissing = true)
    PostgreSQLContainer postgres() {
        return new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));
    }
}
