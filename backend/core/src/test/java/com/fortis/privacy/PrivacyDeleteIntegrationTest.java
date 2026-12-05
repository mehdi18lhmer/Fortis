package com.fortis.privacy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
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
 * POST /v1/privacy/delete-request (ARCHITECTURE.md §11.1). All data is synthetic.
 * Run only this class: ./mvnw test -Dtest=PrivacyDeleteIntegrationTest
 */
@IntegrationTest
class PrivacyDeleteIntegrationTest {

    private static final String URL = "/v1/privacy/delete-request";
    private static final String CONFIRMED = "{\"confirm\": \"DELETE_ALL_MY_DATA\"}";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JdbcClient jdbc;

    private UUID user;
    private UUID other;

    @BeforeEach
    void setUp() {
        user = TestUsers.create(jdbc);
        other = TestUsers.create(jdbc);
    }

    private ResultActions delete(UUID asUser, String body) throws Exception {
        return mvc.perform(post(URL).with(TestUsers.as(asUser)).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    /** Gives a user data in many tables, through the real receipt endpoint where possible. */
    private void fillWithData(UUID owner, String name) throws Exception {
        TestUsers.grantReceiptConsent(jdbc, owner);
        mvc.perform(post("/v1/evidence/receipts").with(TestUsers.as(owner)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"idempotencyKey\": \"" + UUID.randomUUID() + "\", \"text\": \"Synthetic " + name + " 59.99 MAD monthly\"}"))
                .andExpect(status().isCreated());
        UUID merchant = jdbc.sql("INSERT INTO merchants (normalized_name) VALUES (:n) RETURNING id")
                .param("n", name + " " + UUID.randomUUID()).query(UUID.class).single();
        UUID sub = jdbc.sql("""
                        INSERT INTO subscriptions (user_id, merchant_id, state, amount, currency, billing_cycle)
                        VALUES (:u, :m, 'LIKELY', 59.99, 'MAD', 'MONTHLY') RETURNING id""")
                .param("u", owner).param("m", merchant).query(UUID.class).single();
        jdbc.sql("""
                        INSERT INTO value_assessments (user_id, subscription_id, level, evidence_quality, usage_missing, policy_version)
                        VALUES (:u, :s, 'LOW', 'PARTIAL', true, 'value-v1-draft')""")
                .param("u", owner).param("s", sub).update();
        jdbc.sql("""
                        INSERT INTO recommendations (user_id, subscription_id, action, explanation, reason_codes, policy_version, status)
                        VALUES (:u, :s, 'REVIEW', 'Synthetic', '["SYNTHETIC"]', 'value-v1', 'PRESENTED')""")
                .param("u", owner).param("s", sub).update();
        jdbc.sql("INSERT INTO connections (user_id, provider, status) VALUES (:u, 'GMAIL', 'ACTIVE')").param("u", owner).update();
        UUID session = jdbc.sql("INSERT INTO chat_sessions (user_id) VALUES (:u) RETURNING id")
                .param("u", owner).query(UUID.class).single();
        jdbc.sql("INSERT INTO chat_messages (user_id, session_id, role, content) VALUES (:u, :s, 'USER', 'Synthetic question')")
                .param("u", owner).param("s", session).update();
    }

    /** Every table that has a user_id column, read from the live schema (so a new table is covered too). */
    private List<String> userTables() {
        return jdbc.sql("""
                        SELECT table_name FROM information_schema.columns
                         WHERE table_schema = current_schema() AND column_name = 'user_id' ORDER BY table_name""")
                .query(String.class).list();
    }

    private int rowsOf(String table, UUID owner) {
        // table comes from information_schema above, never from a request.
        return jdbc.sql("SELECT count(*) FROM " + table + " WHERE user_id = :u").param("u", owner).query(Integer.class).single();
    }

    private int outboxJobsOf(UUID owner) {
        return jdbc.sql("SELECT count(*) FROM outbox_events WHERE payload ->> 'userId' = :u")
                .param("u", owner.toString()).query(Integer.class).single();
    }

    @Test
    void erasesEveryRowOfTheUserInEveryTableAndTheirQueuedJobs() throws Exception {
        fillWithData(user, "Mine");
        List<String> tables = userTables();
        assertThat(tables).contains("subscriptions", "evidence", "evidence_texts", "consents", "chat_messages", "recommendations");
        assertThat(tables.stream().mapToInt(t -> rowsOf(t, user)).sum()).isGreaterThan(8);
        assertThat(outboxJobsOf(user)).isPositive();

        delete(user, CONFIRMED)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.erasedAt").isNotEmpty())
                .andExpect(jsonPath("$.retained[0]").value("AI_PROVIDER_COPIES"));

        for (String table : tables) {
            assertThat(rowsOf(table, user)).as(table).isZero();
        }
        assertThat(jdbc.sql("SELECT count(*) FROM users WHERE id = :u").param("u", user).query(Integer.class).single()).isZero();
        assertThat(outboxJobsOf(user)).isZero();
    }

    @Test
    void anotherUsersDataIsUntouched() throws Exception {
        fillWithData(user, "Mine");
        fillWithData(other, "Theirs");
        int before = userTables().stream().mapToInt(t -> rowsOf(t, other)).sum();

        delete(user, CONFIRMED).andExpect(status().isOk());

        assertThat(userTables().stream().mapToInt(t -> rowsOf(t, other)).sum()).isEqualTo(before);
        assertThat(outboxJobsOf(other)).isPositive();
    }

    @Test
    void neverRunsWithoutTheExplicitConfirmation() throws Exception {
        fillWithData(user, "Mine");
        for (String body : List.of("{}", "{\"confirm\": \"yes\"}", "{\"confirm\": \"delete_all_my_data\"}")) {
            delete(user, body).andExpect(status().isBadRequest());
        }
        mvc.perform(post(URL).contentType(MediaType.APPLICATION_JSON).content(CONFIRMED)).andExpect(status().isUnauthorized());
        assertThat(rowsOf("subscriptions", user)).isEqualTo(1);
    }

    @Test
    void repeatingTheRequestChangesNothing() throws Exception {
        delete(user, CONFIRMED).andExpect(status().isOk());
        delete(user, CONFIRMED).andExpect(status().isOk());
    }
}
