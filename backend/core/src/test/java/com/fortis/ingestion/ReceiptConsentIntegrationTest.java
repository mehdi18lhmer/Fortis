package com.fortis.ingestion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.support.TransactionTemplate;

import com.fortis.consent.ConsentGate;
import com.fortis.consent.ConsentService;
import com.fortis.support.IntegrationTest;
import com.fortis.support.TestUsers;

/**
 * "User/source consent is verified before ingestion" (ARCHITECTURE.md §19.1, §8.1) for
 * POST /v1/evidence/receipts, on real PostgreSQL. A pasted receipt needs DOCUMENT_UPLOAD + DISCOVERY.
 *
 * Run only this class: ./mvnw test -Dtest=ReceiptConsentIntegrationTest
 */
@IntegrationTest
class ReceiptConsentIntegrationTest {

    private static final String URL = "/v1/evidence/receipts";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private ConsentGate gate;

    @Autowired
    private ConsentService consents;

    @Autowired
    private TransactionTemplate transaction;

    private UUID user;

    @BeforeEach
    void setUp() {
        user = TestUsers.create(jdbc);
    }

    private ResultActions send(UUID asUser, String key) throws Exception {
        return mvc.perform(post(URL).with(TestUsers.as(asUser)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"idempotencyKey\": \"" + key + "\", \"text\": \"Canva Pro 110 MAD\"}"));
    }

    private int storedReceipts(UUID owner) {
        return jdbc.sql("SELECT count(*) FROM evidence WHERE user_id = :u").param("u", owner).query(Integer.class).single();
    }

    private int queuedDiscoveryEvents(UUID owner) {
        return jdbc.sql("""
                        SELECT count(*) FROM outbox_events
                         WHERE event_type = 'EVIDENCE_RECEIVED' AND payload->>'userId' = :u""")
                .param("u", owner.toString()).query(Integer.class).single();
    }

    @Test
    void withoutConsentNothingIsCollectedAndTheAppIsToldWhatToAskFor() throws Exception {
        send(user, "consent-key-1")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.type").value("https://fortis.app/problems/consent-required"))
                .andExpect(jsonPath("$.sourceType").value("DOCUMENT_UPLOAD"))
                .andExpect(jsonPath("$.purpose").value("DISCOVERY"))
                .andExpect(jsonPath("$.policyVersion").value("consent-v1-draft"));

        assertThat(storedReceipts(user)).isZero();
        assertThat(queuedDiscoveryEvents(user)).isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM evidence_texts WHERE user_id = :u").param("u", user)
                .query(Integer.class).single()).isZero(); // the raw text was not kept either
    }

    @Test
    void afterTheUserAllowsItTheReceiptIsAccepted() throws Exception {
        send(user, "consent-key-2").andExpect(status().isForbidden());

        // What the app does after the 403: ask, then grant the exact consent it was told about.
        mvc.perform(post("/v1/consents").with(TestUsers.as(user)).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"sourceType": "DOCUMENT_UPLOAD", "purpose": "DISCOVERY", "policyVersion": "consent-v1-draft"}"""))
                .andExpect(status().isCreated());

        send(user, "consent-key-2").andExpect(status().isCreated());
        assertThat(storedReceipts(user)).isEqualTo(1);
        assertThat(queuedDiscoveryEvents(user)).isEqualTo(1);
    }

    @Test
    void aRevokedConsentStopsIntake() throws Exception {
        UUID consentId = TestUsers.grantReceiptConsent(jdbc, user);
        send(user, "consent-key-3").andExpect(status().isCreated());

        consents.revoke(user, consentId);

        send(user, "consent-key-4").andExpect(status().isForbidden());
        send(user, "consent-key-3").andExpect(status().isForbidden()); // not even a retry after a revoke
        assertThat(storedReceipts(user)).isEqualTo(1);
    }

    @Test
    void onlyTheRightSourceAndPurposeCount() throws Exception {
        jdbc.sql("""
                        INSERT INTO consents (user_id, source_type, purpose, policy_version) VALUES
                          (:u, 'EMAIL_RECEIPT', 'DISCOVERY', 'consent-v1-draft'),
                          (:u, 'DOCUMENT_UPLOAD', 'RECOMMENDATIONS', 'consent-v1-draft')""")
                .param("u", user).update();

        send(user, "consent-key-5").andExpect(status().isForbidden());
        assertThat(storedReceipts(user)).isZero();
    }

    @Test
    void anotherUsersConsentDoesNotCount() throws Exception {
        TestUsers.grantReceiptConsent(jdbc, TestUsers.create(jdbc));

        send(user, "consent-key-6").andExpect(status().isForbidden());
        assertThat(storedReceipts(user)).isZero();
    }

    /**
     * The intake transaction locks the consent row (FOR SHARE) until it commits, so a revoke at the
     * same moment WAITS: the receipt is saved while the consent is active, never after the revoke.
     */
    @Test
    void aRevokeWaitsForAnIntakeThatIsAlreadyInProgress() throws Exception {
        UUID consentId = TestUsers.grantReceiptConsent(jdbc, user);
        CountDownLatch checked = new CountDownLatch(1);
        CountDownLatch finishIntake = new CountDownLatch(1);

        CompletableFuture<Void> intake = CompletableFuture.runAsync(() -> transaction.executeWithoutResult(tx -> {
            assertThat(gate.isActive(user, ReceiptService.CONSENT_SOURCE, ReceiptService.CONSENT_PURPOSE)).isTrue();
            checked.countDown();
            await(finishIntake); // the intake is still "in progress" here
        }));
        assertThat(checked.await(10, TimeUnit.SECONDS)).isTrue();

        CompletableFuture<Void> revoke = CompletableFuture.runAsync(() -> consents.revoke(user, consentId));
        Thread.sleep(500);
        assertThat(revoke).isNotDone(); // blocked by the intake's lock

        finishIntake.countDown();
        intake.get(10, TimeUnit.SECONDS);
        revoke.get(10, TimeUnit.SECONDS); // now it goes through
        assertThat(gate.isActive(user, ReceiptService.CONSENT_SOURCE, ReceiptService.CONSENT_PURPOSE)).isFalse();
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
