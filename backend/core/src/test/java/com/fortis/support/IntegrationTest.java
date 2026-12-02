package com.fortis.support;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

/**
 * Put @IntegrationTest on a test class to get: the WHOLE app (@SpringBootTest), a MockMvc to send
 * HTTP requests, the real PostgreSQL container, and the "test" profile
 * (src/test/resources/application-test.properties: background worker off).
 *
 * One annotation = one shared Spring context for all integration tests, so the app and the
 * database start once, not once per class. (A class that adds @MockitoBean gets its own context.)
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
public @interface IntegrationTest {
}
