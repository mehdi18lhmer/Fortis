package com.fortis.ingestion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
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
import com.jayway.jsonpath.JsonPath;

/**
 * STEPS 1 + 2 — POST /v1/evidence/receipts end to end: HTTP -> security -> service -> PostgreSQL.
 */
@IntegrationTest
class ReceiptIntakeIntegrationTest {

    private static final String URL = "/v1/evidence/receipts";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JdbcClient jdbc;

    private UUID user;

    @BeforeEach
    void newUser() {
        user = TestUsers.create(jdbc);
        TestUsers.grantReceiptConsent(jdbc, user);
    }

    private ResultActions send(UUID asUser, String key, String text) throws Exception {
        return mvc.perform(post(URL).with(TestUsers.as(asUser)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"idempotencyKey\": \"" + key + "\", \"text\": \"" + text + "\"}"));
    }

    @Test
    void aNewReceiptIsStoredForTheLoggedInUserWithItsOutboxEvent() throws Exception {
        String body = send(user, "int-key-0001", "Canva Pro 110 MAD per month")
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        UUID id = UUID.fromString(JsonPath.read(body, "$.receiptId"));

        assertThat(jdbc.sql("SELECT user_id FROM evidence WHERE id = :id").param("id", id)
                .query(UUID.class).single()).isEqualTo(user);
        // The receipt and its "to-do" for the Discovery worker were saved together.
        assertThat(jdbc.sql("SELECT count(*) FROM outbox_events WHERE aggregate_id = :id AND event_type = 'EVIDENCE_RECEIVED'")
                .param("id", id).query(Integer.class).single()).isEqualTo(1);
    }

    @Test
    void aRetryReturnsTheSameReceiptAndDoesNotAddASecondEvent() throws Exception {
        String first = send(user, "int-key-0002", "Canva Pro 110 MAD").andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        String firstId = JsonPath.read(first, "$.receiptId");
        String firstTime = JsonPath.read(first, "$.receivedAt");

        send(user, "int-key-0002", "Canva Pro 110 MAD")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.receiptId").value(firstId))
                .andExpect(jsonPath("$.receivedAt").value(firstTime));

        assertThat(jdbc.sql("SELECT count(*) FROM outbox_events WHERE aggregate_id = :id")
                .param("id", UUID.fromString(firstId)).query(Integer.class).single()).isEqualTo(1);
    }

    @Test
    void sameKeyDifferentTextIs409() throws Exception {
        send(user, "int-key-0003", "Canva Pro 110 MAD").andExpect(status().isCreated());
        send(user, "int-key-0003", "Netflix 99 MAD").andExpect(status().isConflict());
    }

    @Test
    void twoUsersMayUseTheSameKey() throws Exception {
        UUID other = TestUsers.create(jdbc);
        TestUsers.grantReceiptConsent(jdbc, other);
        send(user, "int-key-0004", "Canva Pro 110 MAD").andExpect(status().isCreated());
        send(other, "int-key-0004", "Netflix 99 MAD").andExpect(status().isCreated());
    }

    @Test
    void withoutLoginIs401AndNothingIsStored() throws Exception {
        mvc.perform(post(URL).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"idempotencyKey\": \"int-key-0005\", \"text\": \"x\"}"))
                .andExpect(status().isUnauthorized());
        assertThat(jdbc.sql("SELECT count(*) FROM evidence WHERE idempotency_key = 'int-key-0005'")
                .query(Integer.class).single()).isZero();
    }

    @Test
    void theAppCanReadItsReceiptsStatusButNotSomeoneElses() throws Exception {
        String body = send(user, "int-key-0006", "Canva Pro 110 MAD").andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        String id = JsonPath.read(body, "$.receiptId");

        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(URL + "/" + id)
                        .with(TestUsers.as(user)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.receiptId").value(id))
                .andExpect(jsonPath("$.status").value("RECEIVED"));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(URL + "/" + id)
                        .with(TestUsers.as(TestUsers.create(jdbc))))
                .andExpect(status().isNotFound());
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(URL + "/" + UUID.randomUUID())
                        .with(TestUsers.as(user)))
                .andExpect(status().isNotFound());
    }
}
