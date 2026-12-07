package com.fortis.research;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import com.fortis.orchestration.Workflows;
import com.fortis.support.IntegrationTest;
import com.fortis.support.TestUsers;
import com.fortis.support.VatTestState;

/**
 * The country's VAT check end to end (ADR 0017): real PostgreSQL, FAKE Research Agent (ResearchClient mocked). The
 * rates, pages and quotes are SYNTHETIC test data.
 */
@IntegrationTest
class VatIntegrationTest {

    private static final String TAX_PAGE = "https://www.tax.gov.ma/wps/portal/DGI/tva";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private ResearchWorker worker;

    @Autowired
    private ResearchRepository repository;

    @Autowired
    private Workflows workflows;

    @Autowired
    private Clock clock;

    @Autowired
    private VatChecks vat;

    @Autowired
    private com.fortis.chat.ChatTools chatTools;

    @MockitoBean
    private ResearchClient client;

    private UUID user;

    @BeforeEach
    void setUp() {
        user = TestUsers.create(jdbc);
        jdbc.sql("UPDATE outbox_events SET processed_at = now() WHERE event_type = 'RESEARCH_LOOKUP_REQUESTED' AND processed_at IS NULL")
                .update();
        VatTestState.none(jdbc);
    }

    private UUID subscription(String merchantName) {
        UUID merchant = jdbc.sql("""
                        INSERT INTO merchants (normalized_name) VALUES (:n)
                        ON CONFLICT (normalized_name) DO UPDATE SET normalized_name = EXCLUDED.normalized_name RETURNING id""")
                .param("n", merchantName).query(UUID.class).single();
        return jdbc.sql("""
                        INSERT INTO subscriptions (user_id, merchant_id, plan, state, amount, currency, billing_cycle)
                        VALUES (:u, :m, 'Standard', 'CONFIRMED_BILLING', 80, 'MAD', 'MONTHLY') RETURNING id""")
                .param("u", user).param("m", merchant).query(UUID.class).single();
    }

    private static TaxLookupResponse.Rate rate(String percent, String kind, boolean official, boolean verified) {
        return new TaxLookupResponse.Rate(percent, kind, "taux normal", official ? TAX_PAGE : "https://blog.example/tva",
                official ? "www.tax.gov.ma" : "blog.example", official, verified, "Le taux normal de la TVA est de " + percent + " %.");
    }

    private void taxAnswer(String status, List<TaxLookupResponse.Rate> rates) {
        doAnswer(call -> {
            TaxLookupRequest request = call.getArgument(0);
            return new TaxLookupResponse("ai-api-v1", request.requestId(), status, rates, "official-tax-domains-v1-draft", 3,
                    List.of(), new LookupResponse.Agent("openai/gpt-oss-120b", "tax-lookup-prompt-v1", "tax-lookup-0.1.0", 8000));
        }).when(client).taxLookup(any());
    }

    private int vatLookups() {
        return jdbc.sql("SELECT count(*) FROM research_lookups WHERE provider = 'vat'").query(Integer.class).single();
    }

    private void ageVat(int days) {
        jdbc.sql("""
                        UPDATE research_lookups SET requested_at = requested_at - make_interval(days => :d),
                               completed_at = completed_at - make_interval(days => :d) WHERE provider = 'vat'""")
                .param("d", days).update();
        jdbc.sql("""
                        UPDATE research_findings SET retrieved_at = retrieved_at - make_interval(days => :d),
                               verified_at = verified_at - make_interval(days => :d),
                               expires_at = expires_at - make_interval(days => :d) WHERE provider = 'vat'""")
                .param("d", days).update();
    }

    /** "VAT" reduces to the reserved key, so the watch starts only the country's VAT check for this provider list. */
    private int watch() {
        var scheduler = new PriceWatchScheduler(repository, workflows, clock, vat, "MA", Duration.ofDays(7), Duration.ofDays(1), 20);
        return scheduler.watch(List.of(new ResearchRepository.WatchedProvider("VAT", user)));
    }

    @Test
    void aPriceCheckAlsoReadsTheCountrysVatOnceAndShowsOnlyTheVerifiedOfficialRate() throws Exception {
        UUID sub = subscription("Vatflix" + UUID.randomUUID().toString().substring(0, 6).replaceAll("[0-9]", "x"));
        mvc.perform(post("/v1/subscriptions/" + sub + "/price-check").with(TestUsers.as(user))).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.countryVat").doesNotExist());
        assertThat(vatLookups()).isEqualTo(1);
        // Asking again while it is queued adds nothing, and the VAT check never counts against the user's limit.
        mvc.perform(post("/v1/subscriptions/" + sub + "/price-check").with(TestUsers.as(user))).andExpect(status().isAccepted());
        assertThat(vatLookups()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT requested_by FROM research_lookups WHERE provider = 'vat'").query(UUID.class).optional())
                .isEmpty();

        taxAnswer("COMPLETED", List.of(rate("20", "STANDARD", true, true), rate("20.00", "STANDARD", true, true),
                rate("10", "REDUCED", true, true), rate("30", "DIGITAL_SERVICES", false, false),
                rate("14", "DIGITAL_SERVICES", true, false)));
        doAnswer(call -> new LookupResponse("ai-api-v1", ((LookupRequest) call.getArgument(0)).requestId(), "NO_FINDINGS",
                List.of(), "official-domains-v1-draft", 1, List.of(), null)).when(client).lookup(any());
        assertThat(worker.processDue()).isEqualTo(2); // the price check and the VAT check

        // Only the country went to the AI service.
        ArgumentCaptor<TaxLookupRequest> sent = ArgumentCaptor.forClass(TaxLookupRequest.class);
        verify(client).taxLookup(sent.capture());
        assertThat(sent.getValue().country()).isEqualTo("MA");

        // The unverified 14 % and the blog's 30 % "digital" rates are never shown: the verified standard rate is.
        mvc.perform(get("/v1/subscriptions/" + sub + "/price-check").with(TestUsers.as(user))).andExpect(status().isOk())
                .andExpect(jsonPath("$.countryVat.ratePercent").value("20"))
                .andExpect(jsonPath("$.countryVat.rateKind").value("STANDARD"))
                .andExpect(jsonPath("$.countryVat.sourceDomain").value("www.tax.gov.ma"))
                .andExpect(jsonPath("$.countryVat.country").value("MA"))
                .andExpect(jsonPath("$.countryVat.domainsVersion").value("official-tax-domains-v1-draft"));
        assertThat(jdbc.sql("""
                        SELECT count(*) FROM research_findings
                         WHERE provider = 'vat' AND claim_type = 'TAX_TERMS' AND plan IS NULL AND claimed_amount IS NULL""")
                .query(Integer.class).single()).isEqualTo(5);

        // Fori gets the same rate, with its source and date.
        @SuppressWarnings("unchecked")
        var vatForChat = (Map<String, Object>) chatTools.run(user, com.fortis.chat.ChatTools.RESEARCH_PLAN_OPTIONS,
                Map.of("subscription_id", sub.toString())).get("countryVat");
        assertThat(vatForChat).containsEntry("ratePercent", "20").containsEntry("rateKind", "STANDARD")
                .containsEntry("source", "www.tax.gov.ma");

        // Later the same month: still current, no new check.
        mvc.perform(post("/v1/subscriptions/" + sub + "/price-check").with(TestUsers.as(user))).andExpect(status().isAccepted());
        assertThat(vatLookups()).isEqualTo(1);
    }

    @Test
    void aVerifiedRateIsReadAgainAfterThirtyDaysAndNotBefore() {
        assertThat(watch()).isEqualTo(1);
        taxAnswer("COMPLETED", List.of(rate("20", "STANDARD", true, true)));
        assertThat(worker.processDue()).isEqualTo(1);
        assertThat(vat.current().ratePercent()).isEqualTo("20");

        ageVat(29);
        assertThat(watch()).isZero();
        ageVat(2);
        assertThat(vat.current()).isNull(); // expired: never shown as current
        assertThat(watch()).isEqualTo(1);
    }

    @Test
    void anEmptyAnswerIsRetriedTheNextDayOnlyIfARateWasVerifiedBefore() {
        // Never verified (the rate is only in a PDF, say): a week, so the free model tier is not used every day.
        assertThat(watch()).isEqualTo(1);
        taxAnswer("COMPLETED", List.of(rate("20", "STANDARD", true, false)));
        assertThat(worker.processDue()).isEqualTo(1);
        assertThat(vat.current()).isNull();
        ageVat(2);
        assertThat(watch()).isZero();
        ageVat(6);
        assertThat(watch()).isEqualTo(1);

        // Verified once, then a bad search day: the next day.
        taxAnswer("COMPLETED", List.of(rate("20", "STANDARD", true, true)));
        assertThat(worker.processDue()).isEqualTo(1);
        ageVat(31);
        assertThat(watch()).isEqualTo(1);
        taxAnswer("NO_FINDINGS", List.of());
        assertThat(worker.processDue()).isEqualTo(1);
        assertThat(watch()).isZero();
        ageVat(1);
        assertThat(watch()).isEqualTo(1);
    }

    @Test
    void aMerchantCalledVatNeverReadsOrStartsTheCountrysVatCheckAsItsPriceCheck() throws Exception {
        assertThat(watch()).isEqualTo(1);
        taxAnswer("COMPLETED", List.of(rate("20", "STANDARD", true, true)));
        assertThat(worker.processDue()).isEqualTo(1);

        UUID sub = subscription("VAT");
        mvc.perform(post("/v1/subscriptions/" + sub + "/price-check").with(TestUsers.as(user))).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("NOT_SUPPORTED"))
                .andExpect(jsonPath("$.officialPrices.length()").value(0))
                .andExpect(jsonPath("$.countryVat.ratePercent").value("20"));
        verify(client, never()).lookup(any());
        assertThat(vatLookups()).isEqualTo(1);
    }
}
