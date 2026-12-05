package com.fortis.support;

import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;

/**
 * Helpers to create test users. Every test creates its OWN fresh user, so tests never see each
 * other's receipts and need no cleanup — the same isolation the real app gives real users.
 */
public final class TestUsers {

    private TestUsers() {
    }

    /** Inserts a new row in users and returns its id. */
    public static UUID create(JdbcClient jdbc) {
        UUID id = UUID.randomUUID();
        jdbc.sql("INSERT INTO users (id, identity_ref) VALUES (:id, :ref)")
                .param("id", id)
                .param("ref", "test-" + id)
                .update();
        return id;
    }

    /**
     * Gives the user the consent a pasted receipt needs (DOCUMENT_UPLOAD + DISCOVERY; §19.1), as if
     * they had tapped "Allow". Without it POST /v1/evidence/receipts answers 403.
     */
    public static UUID grantReceiptConsent(JdbcClient jdbc, UUID userId) {
        return jdbc.sql("""
                        INSERT INTO consents (user_id, source_type, purpose, policy_version)
                        VALUES (:id, 'DOCUMENT_UPLOAD', 'DISCOVERY', 'consent-v1-draft') RETURNING id""")
                .param("id", userId)
                .query(UUID.class)
                .single();
    }

    /**
     * Makes a MockMvc request run "as" this user, exactly as if HTTP Basic login had succeeded:
     *   mvc.perform(post(...).with(TestUsers.as(userId)))
     */
    public static RequestPostProcessor as(UUID userId) {
        return user(userId.toString()).roles("USER");
    }
}
