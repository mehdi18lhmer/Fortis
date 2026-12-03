package com.fortis.recommendations;

import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;

import com.fortis.support.IntegrationTest;
import com.fortis.support.TestUsers;

/**
 * STEP C — GET /v1/recommendations shows only PRESENTED suggestions of the caller. This is the test
 * for your TODO in RecommendationQueryRepository.findPresented().
 *
 * Run only this class: ./mvnw test -Dtest=RecommendationReadIntegrationTest
 */
@IntegrationTest
class RecommendationReadIntegrationTest {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JdbcClient jdbc;

    private UUID user;
    private UUID subscription;

    @BeforeEach
    void setUp() {
        user = TestUsers.create(jdbc);
        subscription = subscriptionFor(user, "Synthetic Music");
    }

    private UUID subscriptionFor(UUID owner, String merchantName) {
        UUID m = jdbc.sql("INSERT INTO merchants (normalized_name) VALUES (:n) RETURNING id")
                .param("n", merchantName + " " + UUID.randomUUID()).query(UUID.class).single();
        return jdbc.sql("INSERT INTO subscriptions (user_id, merchant_id, state) VALUES (:u, :m, 'LIKELY') RETURNING id")
                .param("u", owner).param("m", m).query(UUID.class).single();
    }

    private void recommendation(UUID owner, UUID sub, String status, String explanation, String createdAt) {
        jdbc.sql("""
                        INSERT INTO recommendations (user_id, subscription_id, action, explanation, reason_codes,
                                                     policy_version, status, created_at)
                        VALUES (:u, :s, 'KEEP', :e, '["POLICY_DRAFT","DETERMINISTIC_TEMPLATE"]', 'value-v1', :st,
                                CAST(:at AS timestamptz))""")
                .param("u", owner).param("s", sub).param("e", explanation).param("st", status).param("at", createdAt)
                .update();
    }

    @Test
    void onlyPresentedSuggestionsNewestFirst() throws Exception {
        recommendation(user, subscription, "PRESENTED", "older presented", "2026-12-01T10:00:00Z");
        recommendation(user, subscription, "PRESENTED", "newer presented", "2026-12-02T10:00:00Z");
        recommendation(user, subscription, "DRAFT", "draft: not approved", "2026-12-02T11:00:00Z");
        recommendation(user, subscription, "EXPIRED", "replaced", "2026-11-30T10:00:00Z");
        recommendation(user, subscription, "DISMISSED", "already answered", "2026-11-29T10:00:00Z");

        mvc.perform(get("/v1/recommendations").with(TestUsers.as(user)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(2)))
                .andExpect(jsonPath("$[0].explanation").value("newer presented"))
                .andExpect(jsonPath("$[1].explanation").value("older presented"))
                .andExpect(jsonPath("$[0].subscriptionId").value(subscription.toString()))
                .andExpect(jsonPath("$[0].merchant").value(org.hamcrest.Matchers.startsWith("Synthetic Music")))
                .andExpect(jsonPath("$[0].action").value("KEEP"))
                .andExpect(jsonPath("$[0].reasonCodes[1]").value("DETERMINISTIC_TEMPLATE"))
                .andExpect(jsonPath("$[0].requiresUserApproval").value(true))
                .andExpect(jsonPath("$[0].writtenBy").value("TEMPLATE"));
    }

    @Test
    void neverAnotherUsersSuggestions() throws Exception {
        UUID stranger = TestUsers.create(jdbc);
        recommendation(stranger, subscriptionFor(stranger, "Synthetic Video"), "PRESENTED", "not yours", "2026-12-02T10:00:00Z");

        mvc.perform(get("/v1/recommendations").with(TestUsers.as(user)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(0)));
    }

    @Test
    void withoutLoginIs401() throws Exception {
        mvc.perform(get("/v1/recommendations")).andExpect(status().isUnauthorized());
    }
}
