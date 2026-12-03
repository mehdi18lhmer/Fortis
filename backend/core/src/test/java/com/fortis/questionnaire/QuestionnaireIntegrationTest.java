package com.fortis.questionnaire;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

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
 * STEP B — GET/PUT /v1/subscriptions/{id}/questionnaire on real PostgreSQL. This is the test for
 * your TODO in QuestionnaireService.save().
 *
 * Run only this class: ./mvnw test -Dtest=QuestionnaireIntegrationTest
 */
@IntegrationTest
class QuestionnaireIntegrationTest {

    private static final String ANSWERS = """
            {"importance": 5, "satisfaction": 4, "affordability": "MANAGEABLE", "replaceability": "HARD",
             "purpose": "HOUSEHOLD", "notes": "shared with my family"}""";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JdbcClient jdbc;

    private UUID user;
    private UUID subscription;

    @BeforeEach
    void setUp() {
        user = TestUsers.create(jdbc);
        UUID merchant = jdbc.sql("INSERT INTO merchants (normalized_name) VALUES (:n) RETURNING id")
                .param("n", "Synthetic " + UUID.randomUUID()).query(UUID.class).single();
        subscription = jdbc.sql("INSERT INTO subscriptions (user_id, merchant_id, state) VALUES (:u, :m, 'LIKELY') RETURNING id")
                .param("u", user).param("m", merchant).query(UUID.class).single();
    }

    private ResultActions putAnswers(UUID asUser, UUID subscriptionId, String body) throws Exception {
        return mvc.perform(put("/v1/subscriptions/" + subscriptionId + "/questionnaire").with(TestUsers.as(asUser))
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    @Test
    void neverAnsweredGivesNullsNotDefaults() throws Exception {
        mvc.perform(get("/v1/subscriptions/" + subscription + "/questionnaire").with(TestUsers.as(user)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.answers.importance").value(nullValue()))
                .andExpect(jsonPath("$.answers.affordability").value(nullValue()))
                .andExpect(jsonPath("$.answeredAt").value(nullValue()));
    }

    @Test
    void savingStoresTheAnswersAndAsksForAnAnalysisInTheSameTransaction() throws Exception {
        putAnswers(user, subscription, ANSWERS)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.questionnaireVersion").value("questionnaire-v1"))
                .andExpect(jsonPath("$.answers.importance").value(5))
                .andExpect(jsonPath("$.answers.purpose").value("HOUSEHOLD"));

        UUID responseId = jdbc.sql("SELECT id FROM questionnaire_responses WHERE user_id = :u AND subscription_id = :s")
                .param("u", user).param("s", subscription).query(UUID.class).single();
        assertThat(jdbc.sql("SELECT count(*) FROM outbox_events WHERE idempotency_key = :k AND event_type = 'ANALYSIS_REQUESTED'")
                .param("k", "analysis:questionnaire:" + responseId).query(Integer.class).single()).isEqualTo(1);

        mvc.perform(get("/v1/subscriptions/" + subscription + "/questionnaire").with(TestUsers.as(user)))
                .andExpect(jsonPath("$.answers.satisfaction").value(4))
                .andExpect(jsonPath("$.answeredAt").isNotEmpty());
    }

    @Test
    void everySaveIsANewRowAndTheNewestIsCurrent() throws Exception {
        putAnswers(user, subscription, ANSWERS).andExpect(status().isOk());
        putAnswers(user, subscription, "{\"importance\": 2}").andExpect(status().isOk());

        assertThat(jdbc.sql("SELECT count(*) FROM questionnaire_responses WHERE user_id = :u").param("u", user)
                .query(Integer.class).single()).isEqualTo(2);
        mvc.perform(get("/v1/subscriptions/" + subscription + "/questionnaire").with(TestUsers.as(user)))
                .andExpect(jsonPath("$.answers.importance").value(2))
                .andExpect(jsonPath("$.answers.satisfaction").value(nullValue())); // not carried over
    }

    @Test
    void anotherUsersSubscriptionIs404AndNothingIsStored() throws Exception {
        UUID stranger = TestUsers.create(jdbc);

        putAnswers(stranger, subscription, ANSWERS).andExpect(status().isNotFound());
        mvc.perform(get("/v1/subscriptions/" + subscription + "/questionnaire").with(TestUsers.as(stranger)))
                .andExpect(status().isNotFound());
        putAnswers(user, UUID.randomUUID(), ANSWERS).andExpect(status().isNotFound());
        assertThat(jdbc.sql("SELECT count(*) FROM questionnaire_responses WHERE subscription_id = :s")
                .param("s", subscription).query(Integer.class).single()).isZero();
    }

    @Test
    void invalidAnswersAre400WithEveryBadField() throws Exception {
        putAnswers(user, subscription, "{\"importance\": 7, \"affordability\": \"CHEAP\", \"replaceability\": \"easy\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors", hasSize(3)));
    }

    @Test
    void withoutLoginIs401() throws Exception {
        mvc.perform(get("/v1/subscriptions/" + subscription + "/questionnaire")).andExpect(status().isUnauthorized());
    }
}
