package com.fortis.subscriptions;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;

import com.fortis.support.IntegrationTest;
import com.fortis.support.TestUsers;

/**
 * STEP C — The read endpoints on real PostgreSQL, with SYNTHETIC rows written directly by SQL (as if
 * steps 1–B had run). Uses your TODO C1 for the value-assessment endpoint.
 */
@IntegrationTest
class SubscriptionReadIntegrationTest {

    private static final LocalDate SOON = LocalDate.now().plusDays(10);

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JdbcClient jdbc;

    private UUID user;
    private UUID spotify;
    private UUID unknownPrice;

    @BeforeEach
    void setUp() {
        user = TestUsers.create(jdbc);
        spotify = subscription("Spotify", "59.99", "MAD", "MONTHLY", SOON, "STATED_ON_EVIDENCE");
        unknownPrice = subscription("Mystery", null, null, null, null, null);

        UUID evidence = jdbc.sql("""
                        INSERT INTO evidence (user_id, subscription_id, source_type, event_type, status, captured_at,
                                              document_quality, evidence_ref)
                        VALUES (:u, :s, 'PASTED_TEXT', 'SUBSCRIPTION_CLAIM', 'EXTRACTED', now(), 'MEDIUM', 'evidence_texts:x')
                        RETURNING id""").param("u", user).param("s", spotify).query(UUID.class).single();
        jdbc.sql("INSERT INTO evidence_texts (evidence_id, user_id, text) VALUES (:e, :u, 'RAW synthetic receipt text')")
                .param("e", evidence).param("u", user).update();
        jdbc.sql("""
                        INSERT INTO discovery_candidates (user_id, evidence_id, proposed_fields_json, quality,
                                                          extraction_version, review_status, reviewed_at, subscription_id)
                        VALUES (:u, :e, '{"merchant":"Spotify","evidence_quotes":{"merchant":"Synthetic receipt - Spotify",
                                "billing_cycle":"monthly"}}', 'COMPLETE', 'test', 'CONFIRMED', now(), :s)""")
                .param("u", user).param("e", evidence).param("s", spotify).update();

        UUID run = jdbc.sql("""
                        INSERT INTO analysis_runs (user_id, request_id, as_of, time_zone, run_status)
                        VALUES (:u, :r, now(), 'UTC', 'COMPLETED') RETURNING id""")
                .param("u", user).param("r", "analysis:" + UUID.randomUUID()).query(UUID.class).single();
        jdbc.sql("""
                        INSERT INTO analysis_results (user_id, analysis_run_id, subscription_id, component,
                                                      structured_result_json, completeness)
                        VALUES (:u, :run, :s, 'FINANCIAL', '{"monthly_equivalent_display":"59.99","currency":"MAD"}', 'COMPLETE')""")
                .param("u", user).param("run", run).param("s", spotify).update();
        jdbc.sql("""
                        INSERT INTO reminders (user_id, subscription_id, kind, target_date, lead_days, due_at, state)
                        VALUES (:u, :s, 'RENEWAL', :t, 7, now(), 'QUEUED')""")
                .param("u", user).param("s", spotify).param("t", SOON).update();
        jdbc.sql("""
                        INSERT INTO value_assessments (user_id, subscription_id, analysis_run_id, level, evidence_quality,
                                                       usage_missing, policy_version, reasons_json)
                        VALUES (:u, :s, :run, 'HIGH', 'PARTIAL', true, 'value-v1-draft', '["POLICY_DRAFT","STRONG_DECLARED_VALUE"]')""")
                .param("u", user).param("s", spotify).param("run", run).update();
    }

    private UUID subscription(String merchant, String amount, String currency, String cycle, LocalDate renewal, String basis) {
        UUID m = jdbc.sql("INSERT INTO merchants (normalized_name) VALUES (:n) RETURNING id")
                .param("n", merchant + " " + UUID.randomUUID()).query(UUID.class).single();
        return jdbc.sql("""
                        INSERT INTO subscriptions (user_id, merchant_id, plan, amount, currency, billing_cycle,
                                                   next_renewal, next_renewal_basis, state)
                        VALUES (:u, :m, 'Synthetic', CAST(:a AS numeric), :c, :cy, :r, :b, 'LIKELY') RETURNING id""")
                .param("u", user).param("m", m).param("a", amount).param("c", currency).param("cy", cycle)
                .param("r", renewal).param("b", basis).query(UUID.class).single();
    }

    @Test
    void listsMyCardsSoonestRenewalFirstWithHonestUnknowns() throws Exception {
        mvc.perform(get("/v1/subscriptions").with(TestUsers.as(user)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(2)))
                .andExpect(jsonPath("$[0].id").value(spotify.toString()))
                .andExpect(jsonPath("$[0].merchant").value(containsString("Spotify")))
                .andExpect(jsonPath("$[0].price.amount").value("59.99"))
                .andExpect(jsonPath("$[0].price.billingCycle").value("MONTHLY"))
                .andExpect(jsonPath("$[0].monthlyEquivalent.amount").value("59.99"))
                .andExpect(jsonPath("$[0].nextRenewal").value(SOON.toString()))
                .andExpect(jsonPath("$[0].nextRenewalBasis").value("STATED_ON_EVIDENCE"))
                .andExpect(jsonPath("$[0].state").value("LIKELY"))
                .andExpect(jsonPath("$[0].evidenceCount").value(1))
                .andExpect(jsonPath("$[0].nextReminder.leadDays").value(7))
                .andExpect(jsonPath("$[0].usageCoverage").value("NONE_CONNECTED"))
                // the unknown one: nulls, never zeros
                .andExpect(jsonPath("$[1].id").value(unknownPrice.toString()))
                .andExpect(jsonPath("$[1].price.amount").value(nullValue()))
                .andExpect(jsonPath("$[1].monthlyEquivalent").value(nullValue()))
                .andExpect(jsonPath("$[1].nextRenewal").value(nullValue()))
                .andExpect(jsonPath("$[1].nextReminder").value(nullValue()));
    }

    @Test
    void anotherUserSeesNoneOfIt() throws Exception {
        UUID stranger = TestUsers.create(jdbc);
        mvc.perform(get("/v1/subscriptions").with(TestUsers.as(stranger)))
                .andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(0)));
        mvc.perform(get("/v1/subscriptions/" + spotify).with(TestUsers.as(stranger))).andExpect(status().isNotFound());
        mvc.perform(get("/v1/subscriptions/" + spotify + "/evidence").with(TestUsers.as(stranger))).andExpect(status().isNotFound());
        mvc.perform(get("/v1/subscriptions/" + spotify + "/value-assessment").with(TestUsers.as(stranger))).andExpect(status().isNotFound());
    }

    @Test
    void overlapsListMyServicesThatMayDoTheSameJobAndNoOneElses() throws Exception {
        subscription("Deezer", "64.99", "MAD", "MONTHLY", SOON, "STATED_ON_EVIDENCE"); // no analysis yet: monthly unknown

        mvc.perform(get("/v1/subscriptions/overlaps").with(TestUsers.as(user)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mappingVersion").value(ServiceCategories.VERSION))
                .andExpect(jsonPath("$.overlaps.length()").value(1))
                .andExpect(jsonPath("$.overlaps[0].kind").value("SAME_JOB"))
                .andExpect(jsonPath("$.overlaps[0].category").value("MUSIC_STREAMING"))
                .andExpect(jsonPath("$.overlaps[0].job").value("music streaming"))
                .andExpect(jsonPath("$.overlaps[0].members.length()").value(2))
                // Only Spotify's monthly amount is known, so the total is a minimum and says so.
                .andExpect(jsonPath("$.overlaps[0].monthlyTotals[0].monthly").value("59.99"))
                .andExpect(jsonPath("$.overlaps[0].totalComplete").value(false));

        UUID stranger = TestUsers.create(jdbc);
        mvc.perform(get("/v1/subscriptions/overlaps").with(TestUsers.as(stranger)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.overlaps.length()").value(0));
    }

    @Test
    void oneCard() throws Exception {
        mvc.perform(get("/v1/subscriptions/" + spotify).with(TestUsers.as(user)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(spotify.toString()));
        mvc.perform(get("/v1/subscriptions/" + UUID.randomUUID()).with(TestUsers.as(user))).andExpect(status().isNotFound());
    }

    @Test
    void evidenceShowsTheSupportingQuotesButNeverTheRawText() throws Exception {
        mvc.perform(get("/v1/subscriptions/" + spotify + "/evidence").with(TestUsers.as(user)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].sourceType").value("PASTED_TEXT"))
                .andExpect(jsonPath("$[0].supportingQuotes.merchant").value("Synthetic receipt - Spotify"))
                .andExpect(jsonPath("$[0].supportingQuotes.billingCycle").value("monthly"))
                .andExpect(content().string(not(containsString("RAW synthetic receipt text"))));
    }

    @Test
    void theDraftPolicysLabelIsWithheld() throws Exception {
        mvc.perform(get("/v1/subscriptions/" + spotify + "/value-assessment").with(TestUsers.as(user)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.level").value(nullValue()))
                .andExpect(jsonPath("$.withheldReason").value("POLICY_NOT_APPROVED"))
                .andExpect(jsonPath("$.policyVersion").value("value-v1-draft"))
                .andExpect(content().string(not(containsString("HIGH"))))
                .andExpect(content().string(not(containsString("STRONG_DECLARED_VALUE"))));
    }

    @Test
    void notAssessedYetSaysSo() throws Exception {
        mvc.perform(get("/v1/subscriptions/" + unknownPrice + "/value-assessment").with(TestUsers.as(user)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.withheldReason").value("NOT_ASSESSED_YET"));
    }

    @Test
    void withoutLoginIs401() throws Exception {
        mvc.perform(get("/v1/subscriptions")).andExpect(status().isUnauthorized());
    }
}
