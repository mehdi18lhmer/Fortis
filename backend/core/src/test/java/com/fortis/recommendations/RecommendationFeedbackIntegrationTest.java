package com.fortis.recommendations;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import com.fortis.support.IntegrationTest;
import com.fortis.support.TestUsers;

/**
 * POST /v1/recommendations/{id}/feedback on real PostgreSQL (ARCHITECTURE.md §11.1, §12, §19.9).
 *
 * Run only this class: ./mvnw test -Dtest=RecommendationFeedbackIntegrationTest
 */
@IntegrationTest
class RecommendationFeedbackIntegrationTest {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JdbcClient jdbc;

    private UUID user;
    private UUID subscription;

    @BeforeEach
    void setUp() {
        user = TestUsers.create(jdbc);
        subscription = subscriptionFor(user);
    }

    private UUID subscriptionFor(UUID owner) {
        UUID m = jdbc.sql("INSERT INTO merchants (normalized_name) VALUES (:n) RETURNING id")
                .param("n", "Synthetic Feedback " + UUID.randomUUID()).query(UUID.class).single();
        return jdbc.sql("INSERT INTO subscriptions (user_id, merchant_id, state) VALUES (:u, :m, 'LIKELY') RETURNING id")
                .param("u", owner).param("m", m).query(UUID.class).single();
    }

    private UUID recommendation(UUID owner, UUID sub, String status) {
        return jdbc.sql("""
                        INSERT INTO recommendations (user_id, subscription_id, action, explanation, policy_version, status)
                        VALUES (:u, :s, 'REVIEW', 'x', 'value-v1', :st) RETURNING id""")
                .param("u", owner).param("s", sub).param("st", status).query(UUID.class).single();
    }

    private ResultActions feedback(UUID asUser, UUID recommendationId, String json) throws Exception {
        return mvc.perform(post("/v1/recommendations/" + recommendationId + "/feedback").with(TestUsers.as(asUser))
                .contentType(MediaType.APPLICATION_JSON).content(json));
    }

    private int feedbackRows(UUID owner) {
        return jdbc.sql("SELECT count(*) FROM recommendation_feedback WHERE user_id = :u").param("u", owner)
                .query(Integer.class).single();
    }

    @Test
    void feedbackOnAShownSuggestionIsStored() throws Exception {
        UUID rec = recommendation(user, subscription, "PRESENTED");

        feedback(user, rec, """
                {"helpfulness": 2, "correctedValueLevel": "HIGH", "userReportedAction": "KEPT",
                 "comments": "  I use it every day  "}""")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.recommendationId").value(rec.toString()))
                .andExpect(jsonPath("$.helpfulness").value(2))
                .andExpect(jsonPath("$.correctedValueLevel").value("HIGH"))
                .andExpect(jsonPath("$.userReportedAction").value("KEPT"))
                .andExpect(jsonPath("$.comments").value("I use it every day"))
                .andExpect(jsonPath("$.createdAt").isNotEmpty());

        Map<String, Object> row = jdbc.sql("""
                        SELECT helpfulness, corrected_value_level, user_reported_action
                          FROM recommendation_feedback WHERE user_id = :u""")
                .param("u", user).query().singleRow();
        assertThat(row).containsEntry("corrected_value_level", "HIGH").containsEntry("user_reported_action", "KEPT");
        assertThat(((Number) row.get("helpfulness")).intValue()).isEqualTo(2);
    }

    @Test
    void feedbackChangesNothingElse() throws Exception {
        UUID rec = recommendation(user, subscription, "PRESENTED");
        jdbc.sql("""
                        INSERT INTO value_assessments (user_id, subscription_id, level, evidence_quality, usage_missing, policy_version)
                        VALUES (:u, :s, 'LOW', 'PARTIAL', true, 'value-v1')""")
                .param("u", user).param("s", subscription).update();

        feedback(user, rec, """
                {"correctedValueLevel": "HIGH", "userReportedAction": "CANCELLED_REPORTED"}""")
                .andExpect(status().isCreated());

        // §19.9: the stored label is still the policy's. §19.7: a reported cancellation is not a confirmed one.
        assertThat(jdbc.sql("SELECT level FROM value_assessments WHERE subscription_id = :s").param("s", subscription)
                .query(String.class).single()).isEqualTo("LOW");
        assertThat(jdbc.sql("SELECT status FROM recommendations WHERE id = :r").param("r", rec)
                .query(String.class).single()).isEqualTo("PRESENTED");
        assertThat(jdbc.sql("SELECT state FROM subscriptions WHERE id = :s").param("s", subscription)
                .query(String.class).single()).isEqualTo("LIKELY");
    }

    @Test
    void theUserMayChangeTheirMindAndTheHistoryIsKept() throws Exception {
        UUID rec = recommendation(user, subscription, "PRESENTED");
        feedback(user, rec, "{\"helpfulness\": 5}").andExpect(status().isCreated());
        feedback(user, rec, "{\"helpfulness\": 1}").andExpect(status().isCreated());
        assertThat(feedbackRows(user)).isEqualTo(2);
    }

    @Test
    void answeredOrReplacedSuggestionsCanStillGetFeedback() throws Exception {
        for (String status : new String[] {"ACCEPTED", "DISMISSED", "EXPIRED"}) {
            feedback(user, recommendation(user, subscription, status), "{\"helpfulness\": 3}")
                    .andExpect(status().isCreated());
        }
    }

    @Test
    void aDraftTheUserNeverSawIs404() throws Exception {
        feedback(user, recommendation(user, subscription, "DRAFT"), "{\"helpfulness\": 3}")
                .andExpect(status().isNotFound());
        assertThat(feedbackRows(user)).isZero();
    }

    @Test
    void anotherUsersSuggestionIs404AndNothingIsStored() throws Exception {
        UUID stranger = TestUsers.create(jdbc);
        UUID theirs = recommendation(stranger, subscriptionFor(stranger), "PRESENTED");

        feedback(user, theirs, "{\"helpfulness\": 1}").andExpect(status().isNotFound());
        feedback(user, UUID.randomUUID(), "{\"helpfulness\": 1}").andExpect(status().isNotFound());
        assertThat(feedbackRows(user)).isZero();
        assertThat(feedbackRows(stranger)).isZero();
    }

    @Test
    void emptyOrInvalidFeedbackIs400() throws Exception {
        UUID rec = recommendation(user, subscription, "PRESENTED");

        feedback(user, rec, "{\"comments\": \"   \"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("notEmpty"));
        feedback(user, rec, """
                {"helpfulness": 9, "correctedValueLevel": "AMAZING", "userReportedAction": "CANCELLED",
                 "comments": "%s"}""".formatted("x".repeat(2001)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[*].field").value(
                        containsInAnyOrder("comments", "correctedValueLevel", "helpfulness", "userReportedAction")));
        assertThat(feedbackRows(user)).isZero();
    }

    @Test
    void withoutLoginIs401() throws Exception {
        mvc.perform(post("/v1/recommendations/" + UUID.randomUUID() + "/feedback")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"helpfulness\": 3}"))
                .andExpect(status().isUnauthorized());
    }
}
