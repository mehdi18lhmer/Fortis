package com.fortis.discovery;

import static com.fortis.discovery.DiscoveryFixtures.CANVA_RECEIPT;
import static com.fortis.discovery.DiscoveryFixtures.canvaFields;
import static com.fortis.discovery.DiscoveryFixtures.candidateFor;
import static com.fortis.discovery.DiscoveryFixtures.completed;
import static com.fortis.discovery.DiscoveryFixtures.f;
import static com.fortis.discovery.DiscoveryFixtures.receiptProcessed;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import com.fortis.ingestion.ReceiptService;
import com.fortis.support.IntegrationTest;
import com.fortis.support.TestUsers;
import com.jayway.jsonpath.JsonPath;

/**
 * STEP 4 — The user reviews a discovery over HTTP: list, confirm (with or without corrections),
 * reject. This is the test for your TODO in DiscoveryReviewService.confirm().
 *
 * Run only this class: ./mvnw test -Dtest=DiscoveryReviewIntegrationTest
 */
@IntegrationTest
class DiscoveryReviewIntegrationTest {

    @MockitoBean
    private DiscoveryClient client;

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ReceiptService receipts;

    @Autowired
    private DiscoveryWorker worker;

    @Autowired
    private DiscoveryReviewService reviews;

    @Autowired
    private TransactionTemplate transactions;

    @Autowired
    private JdbcClient jdbc;

    private UUID user;

    @BeforeEach
    void setUp() {
        DiscoveryFixtures.drainOutbox(jdbc);
        user = TestUsers.create(jdbc);
        TestUsers.grantReceiptConsent(jdbc, user);
    }

    /** Receipt -> worker -> candidate for this user; returns the candidate id. */
    private UUID candidate(Map<String, ExtractionResponse.ExtractedField> fields) {
        return candidate(CANVA_RECEIPT, fields);
    }

    private UUID candidate(String receiptText, Map<String, ExtractionResponse.ExtractedField> fields) {
        UUID evidenceId = receiptProcessed(receipts, worker, client, user, receiptText, completed(fields));
        return candidateFor(jdbc, evidenceId);
    }

    private ResultActions confirm(UUID asUser, UUID candidateId, String body) throws Exception {
        var request = post("/v1/discoveries/" + candidateId + "/confirm").with(TestUsers.as(asUser));
        if (body != null) {
            request = request.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        return mvc.perform(request);
    }

    private Map<String, Object> subscription(UUID id) {
        return jdbc.sql("""
                        SELECT s.user_id, s.plan, s.amount, s.currency, s.billing_cycle, s.next_renewal, s.state,
                               m.normalized_name AS merchant
                          FROM subscriptions s JOIN merchants m ON m.id = s.merchant_id
                         WHERE s.id = :id""")
                .param("id", id).query().singleRow();
    }

    @Test
    void listsOnlyMyPendingDiscoveriesInTheAppsFormat() throws Exception {
        UUID mine = candidate(canvaFields());
        UUID stranger = TestUsers.create(jdbc);

        mvc.perform(get("/v1/discoveries").with(TestUsers.as(user)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].id").value(mine.toString()))
                .andExpect(jsonPath("$[0].fields.merchant").value("Canva"))
                .andExpect(jsonPath("$[0].fields.billingCycle").value("MONTHLY"))
                .andExpect(jsonPath("$[0].evidenceQuotes.amount").value("Total paid: 110.00 MAD"))
                .andExpect(jsonPath("$[0].quality").value("COMPLETE"))
                .andExpect(jsonPath("$[0].reviewStatus").value("PENDING_USER_REVIEW"));

        mvc.perform(get("/v1/discoveries").with(TestUsers.as(stranger)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(0)));
    }

    @Test
    void confirmingCreatesALikelySubscriptionLinkedToItsEvidence() throws Exception {
        UUID candidateId = candidate(canvaFields());

        String body = confirm(user, candidateId, null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reviewStatus").value("CONFIRMED"))
                .andReturn().getResponse().getContentAsString();
        UUID subscriptionId = UUID.fromString(JsonPath.read(body, "$.subscriptionId"));

        assertThat(subscription(subscriptionId))
                .containsEntry("user_id", user)
                .containsEntry("merchant", "Canva")
                .containsEntry("plan", "Canva Pro")
                .containsEntry("currency", "MAD")
                .containsEntry("billing_cycle", "MONTHLY")
                .containsEntry("state", "LIKELY");
        assertThat((BigDecimal) subscription(subscriptionId).get("amount")).isEqualByComparingTo("110.00");
        assertThat(subscription(subscriptionId).get("next_renewal").toString()).isEqualTo("2026-12-21");

        var candidateRow = jdbc.sql("SELECT review_status, subscription_id, reviewed_at, evidence_id FROM discovery_candidates WHERE id = :id")
                .param("id", candidateId).query().singleRow();
        assertThat(candidateRow).containsEntry("review_status", "CONFIRMED").containsEntry("subscription_id", subscriptionId);
        assertThat(candidateRow.get("reviewed_at")).isNotNull();
        assertThat(jdbc.sql("SELECT subscription_id FROM evidence WHERE id = :e")
                .param("e", candidateRow.get("evidence_id")).query(UUID.class).single()).isEqualTo(subscriptionId);
        // Step A: the date came from the receipt, and an analysis was requested in the same transaction.
        assertThat(jdbc.sql("SELECT next_renewal_basis FROM subscriptions WHERE id = :id")
                .param("id", subscriptionId).query(String.class).single()).isEqualTo("STATED_ON_EVIDENCE");
        assertThat(jdbc.sql("""
                        SELECT count(*) FROM outbox_events
                         WHERE event_type = 'ANALYSIS_REQUESTED' AND idempotency_key = :k AND aggregate_id = :u""")
                .param("k", "analysis:candidate-confirmed:" + candidateId).param("u", user)
                .query(Integer.class).single()).isEqualTo(1);
    }

    @Test
    void confirmingTwiceIs409AndCreatesNothingNew() throws Exception {
        UUID candidateId = candidate(canvaFields());
        confirm(user, candidateId, null).andExpect(status().isOk());

        confirm(user, candidateId, null)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.title").value("Already reviewed"));
        assertThat(jdbc.sql("SELECT count(*) FROM subscriptions WHERE user_id = :u").param("u", user)
                .query(Integer.class).single()).isEqualTo(1);
    }

    @Test
    void confirmedReceiptPersistsExactChargeOnceUsingItsExplicitPaymentDate() throws Exception {
        Map<String, ExtractionResponse.ExtractedField> fields = canvaFields();
        fields.put("charge_date", f("2026-11-20", "Payment date: 2026-11-20"));
        UUID candidateId = candidate(CANVA_RECEIPT + "Payment date: 2026-11-20\n", fields);
        confirm(user, candidateId, null).andExpect(status().isOk());
        confirm(user, candidateId, null).andExpect(status().isConflict());

        var charge = jdbc.sql("SELECT user_id,subscription_id,amount,currency,charged_at,evidence_id FROM subscription_charges")
                .query().singleRow();
        assertThat(charge).containsEntry("user_id", user).containsEntry("currency", "MAD");
        assertThat(charge.get("charged_at").toString()).isEqualTo("2026-11-20");
        assertThat((BigDecimal) charge.get("amount")).isEqualByComparingTo("110.00");
        assertThat(charge.get("evidence_id")).isNotNull();
    }

    @Test
    void rejectedReceiptCreatesNoCharge() throws Exception {
        Map<String, ExtractionResponse.ExtractedField> fields = canvaFields();
        fields.put("charge_date", f("2026-11-20", "Payment date: 2026-11-20"));
        UUID candidateId = candidate(CANVA_RECEIPT + "Payment date: 2026-11-20\n", fields);
        mvc.perform(post("/v1/discoveries/" + candidateId + "/reject").with(TestUsers.as(user)))
                .andExpect(status().isOk());
        assertThat(jdbc.sql("SELECT count(*) FROM subscription_charges WHERE user_id=:user").param("user", user)
                .query(Integer.class).single()).isZero();
    }

    @Test
    void confirmationRollbackAlsoRollsBackTheCharge() {
        Map<String, ExtractionResponse.ExtractedField> fields = canvaFields();
        fields.put("charge_date", f("2026-11-20", "Payment date: 2026-11-20"));
        UUID candidateId = candidate(CANVA_RECEIPT + "Payment date: 2026-11-20\n", fields);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> transactions.executeWithoutResult(tx -> {
            reviews.confirm(user, candidateId, DiscoveryCorrections.NONE);
            throw new IllegalStateException("force transaction rollback");
        })).isInstanceOf(IllegalStateException.class);
        assertThat(jdbc.sql("SELECT count(*) FROM subscription_charges WHERE user_id=:user").param("user", user)
                .query(Integer.class).single()).isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM subscriptions WHERE user_id=:user").param("user", user)
                .query(Integer.class).single()).isZero();
    }

    @Test
    void anotherUsersDiscoveryIs404AndUntouched() throws Exception {
        UUID candidateId = candidate(canvaFields());
        UUID stranger = TestUsers.create(jdbc);

        confirm(stranger, candidateId, null).andExpect(status().isNotFound());
        mvc.perform(post("/v1/discoveries/" + candidateId + "/reject").with(TestUsers.as(stranger)))
                .andExpect(status().isNotFound());
        confirm(user, UUID.randomUUID(), null).andExpect(status().isNotFound());
        assertThat(jdbc.sql("SELECT review_status FROM discovery_candidates WHERE id = :id")
                .param("id", candidateId).query(String.class).single()).isEqualTo("PENDING_USER_REVIEW");
    }

    @Test
    void aNonUuidIdIs400() throws Exception {
        mvc.perform(post("/v1/discoveries/not-a-uuid/confirm").with(TestUsers.as(user)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void withoutLoginIs401() throws Exception {
        mvc.perform(get("/v1/discoveries")).andExpect(status().isUnauthorized());
    }

    @Test
    void correctionsWinAndTheStatusSaysCorrected() throws Exception {
        UUID candidateId = candidate(canvaFields());

        String body = confirm(user, candidateId, "{\"plan\": \"Pro\", \"renewalDate\": \"2027-01-05\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reviewStatus").value("CORRECTED"))
                .andReturn().getResponse().getContentAsString();

        var sub = subscription(UUID.fromString(JsonPath.read(body, "$.subscriptionId")));
        assertThat(sub).containsEntry("plan", "Pro");
        assertThat(sub.get("next_renewal").toString()).isEqualTo("2027-01-05");
        assertThat(jdbc.sql("SELECT next_renewal_basis FROM subscriptions WHERE id = :id")
                .param("id", UUID.fromString(JsonPath.read(body, "$.subscriptionId"))).query(String.class).single())
                .isEqualTo("USER_PROVIDED"); // the user typed the date
    }

    @Test
    void invalidCorrectionsAre400() throws Exception {
        UUID candidateId = candidate(canvaFields());

        confirm(user, candidateId, "{\"currency\": \"mad\", \"amount\": \"-1\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors", hasSize(2)));
    }

    @Test
    void aDiscoveryWithoutMerchantNeedsTheUserToNameIt() throws Exception {
        Map<String, ExtractionResponse.ExtractedField> fields = canvaFields();
        fields.put("merchant", null);
        UUID candidateId = candidate(fields);

        confirm(user, candidateId, null)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("merchant"));
        assertThat(jdbc.sql("SELECT count(*) FROM outbox_events WHERE idempotency_key = :k")
                .param("k", "analysis:candidate-confirmed:" + candidateId).query(Integer.class).single())
                .isZero(); // rolled back together with the failed confirm
        // The failed confirm rolled back: still pending, no subscription.
        assertThat(jdbc.sql("SELECT review_status FROM discovery_candidates WHERE id = :id")
                .param("id", candidateId).query(String.class).single()).isEqualTo("PENDING_USER_REVIEW");

        confirm(user, candidateId, "{\"merchant\": \"Canva\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reviewStatus").value("CORRECTED"));
    }

    @Test
    void aSecondReceiptOfTheSameMerchantUpdatesTheSameSubscription() throws Exception {
        UUID first = candidate(canvaFields());
        String body = confirm(user, first, null).andReturn().getResponse().getContentAsString();
        UUID subscriptionId = UUID.fromString(JsonPath.read(body, "$.subscriptionId"));

        // Same merchant written differently, a new price, and NO renewal date this time.
        String laterReceipt = """
                Synthetic receipt — canva
                Plan: Canva Pro (monthly)
                Total paid: 120.00 MAD
                """;
        Map<String, ExtractionResponse.ExtractedField> later = canvaFields();
        later.put("merchant", f("canva", "Synthetic receipt — canva")); // case differs
        later.put("amount", f("120.00", "Total paid: 120.00 MAD"));
        later.put("currency", f("MAD", "Total paid: 120.00 MAD"));
        later.put("renewal_date", null);
        UUID second = candidate(laterReceipt, later);

        confirm(user, second, null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.subscriptionId").value(subscriptionId.toString()));

        var sub = subscription(subscriptionId);
        assertThat((BigDecimal) sub.get("amount")).isEqualByComparingTo("120.00");
        assertThat(sub.get("next_renewal").toString()).isEqualTo(LocalDate.parse("2026-12-21").toString()); // kept
        assertThat(jdbc.sql("SELECT count(*) FROM subscriptions WHERE user_id = :u").param("u", user)
                .query(Integer.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT count(*) FROM merchants WHERE lower(normalized_name) = 'canva'")
                .query(Integer.class).single()).isEqualTo(1);
    }

    @Test
    void concurrentConfirmationsForTheSameMerchantShareOneSubscription() throws Exception {
        UUID first = candidate(canvaFields());
        UUID second = candidate(CANVA_RECEIPT + "\nSecond receipt.", canvaFields());
        var start = new CyclicBarrier(2);

        try (var executor = Executors.newFixedThreadPool(2)) {
            var firstResult = executor.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return confirm(user, first, null).andExpect(status().isOk())
                        .andReturn().getResponse().getContentAsString();
            });
            var secondResult = executor.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return confirm(user, second, null).andExpect(status().isOk())
                        .andReturn().getResponse().getContentAsString();
            });
            String firstSubscription = JsonPath.read(firstResult.get(10, TimeUnit.SECONDS), "$.subscriptionId");
            String secondSubscription = JsonPath.read(secondResult.get(10, TimeUnit.SECONDS), "$.subscriptionId");
            assertThat(secondSubscription).isEqualTo(firstSubscription);
        }
        assertThat(jdbc.sql("SELECT count(*) FROM subscriptions WHERE user_id = :u").param("u", user)
                .query(Integer.class).single()).isEqualTo(1);
    }

    @Test
    void rejectingCreatesNothingAndCannotBeUndoneByConfirm() throws Exception {
        UUID candidateId = candidate(canvaFields());

        mvc.perform(post("/v1/discoveries/" + candidateId + "/reject").with(TestUsers.as(user)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reviewStatus").value("REJECTED"));
        confirm(user, candidateId, null).andExpect(status().isConflict());
        assertThat(jdbc.sql("SELECT count(*) FROM subscriptions WHERE user_id = :u").param("u", user)
                .query(Integer.class).single()).isZero();
    }
}
