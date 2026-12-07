package com.fortis.research;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import com.fortis.common.ai.AiServiceException;
import com.fortis.support.IntegrationTest;
import com.fortis.support.TestUsers;

/**
 * Price check end to end with a FAKE AI service (ResearchClient mocked). Provider names are synthetic
 * and unique per test, because lookups are shared by all users of a provider. Prices are made up.
 */
@IntegrationTest
class PriceCheckIntegrationTest {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private ResearchWorker worker;

    @Autowired
    private com.fortis.chat.ChatTools chatTools;

    @MockitoBean
    private ResearchClient client;

    private UUID user;
    private String provider;

    @BeforeEach
    void setUp() {
        user = TestUsers.create(jdbc);
        // Letters only (a name, not a domain-like string): each of 8 hex digits becomes one letter a..p.
        provider = "Synthfy" + UUID.randomUUID().toString().substring(0, 8).chars()
                .mapToObj(c -> String.valueOf((char) ('a' + Character.digit(c, 16))))
                .collect(java.util.stream.Collectors.joining());
        jdbc.sql("UPDATE outbox_events SET processed_at = now() WHERE event_type = 'RESEARCH_LOOKUP_REQUESTED' AND processed_at IS NULL")
                .update();
        com.fortis.support.VatTestState.answeredJustNow(jdbc); // not about VAT (VatIntegrationTest is)
    }

    private UUID subscription(UUID owner, String plan, String amount) {
        UUID merchant = jdbc.sql("""
                        INSERT INTO merchants (normalized_name) VALUES (:n)
                        ON CONFLICT (normalized_name) DO UPDATE SET normalized_name = EXCLUDED.normalized_name RETURNING id""")
                .param("n", provider).query(UUID.class).single();
        return jdbc.sql("""
                        INSERT INTO subscriptions (user_id, merchant_id, plan, state, amount, currency, billing_cycle)
                        VALUES (:u, :m, :p, 'LIKELY', CAST(:a AS numeric), 'MAD', 'MONTHLY') RETURNING id""")
                .param("u", owner).param("m", merchant).param("p", plan).param("a", amount).query(UUID.class).single();
    }

    private LookupResponse.Finding finding(String plan, String amount, boolean official, boolean verified) {
        return new LookupResponse.Finding(plan, amount, "MAD", "MONTHLY", "UNKNOWN",
                official ? "https://www.synthfy.example/ma/premium" : "https://blog.example/prices",
                official ? "www.synthfy.example" : "blog.example", official, verified, plan + " " + amount + " MAD/mois");
    }

    private void answer(String status, List<LookupResponse.Finding> findings) {
        when(client.lookup(any())).thenAnswer(call -> {
            LookupRequest request = call.getArgument(0);
            return new LookupResponse("ai-api-v1", request.requestId(), status, findings, "official-domains-v1-draft", 3,
                    List.of(), new LookupResponse.Agent("openai/gpt-oss-120b", "price-lookup-prompt-v1", "price-lookup-0.1.0", 9000));
        });
    }

    private String path(UUID subscription) {
        return "/v1/subscriptions/" + subscription + "/price-check";
    }

    @Test
    void checkingQueuesOneLookupThenShowsOnlyVerifiedPricesAndTheComparison() throws Exception {
        UUID sub = subscription(user, "Premium Individuel", "49.99");
        mvc.perform(get(path(sub)).with(TestUsers.as(user))).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("NOT_CHECKED"));

        mvc.perform(post(path(sub)).with(TestUsers.as(user))).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("CHECKING"));
        // Another user with the same provider joins the queued lookup: still one.
        UUID other = TestUsers.create(jdbc);
        UUID otherSub = subscription(other, "Duo", "60");
        mvc.perform(post(path(otherSub)).with(TestUsers.as(other))).andExpect(status().isAccepted());
        assertThat(jdbc.sql("SELECT count(*) FROM research_lookups WHERE provider_name = :p").param("p", provider)
                .query(Integer.class).single()).isEqualTo(1);

        answer("COMPLETED", List.of(finding("Premium Personnel", "45", true, true), finding("Premium Duo", "60", true, true),
                finding("Premium Personnel", "39", true, false), finding("Premium Personnel", "30", false, false)));
        assertThat(worker.processDue()).isEqualTo(1);

        // Only public facts went to the AI service.
        ArgumentCaptor<LookupRequest> sent = ArgumentCaptor.forClass(LookupRequest.class);
        verify(client).lookup(sent.capture());
        assertThat(sent.getValue().provider()).isEqualTo(provider);
        assertThat(sent.getValue().plan()).isNull();
        assertThat(sent.getValue().country()).isEqualTo("MA");

        mvc.perform(get(path(sub)).with(TestUsers.as(user))).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DONE"))
                .andExpect(jsonPath("$.officialPrices.length()").value(2))
                .andExpect(jsonPath("$.officialPrices[0].plan").value("Premium Personnel"))
                .andExpect(jsonPath("$.officialPrices[0].amount").value("45"))
                .andExpect(jsonPath("$.officialPrices[0].matchesYourPlan").value(true))
                .andExpect(jsonPath("$.officialPrices[1].matchesYourPlan").value(false))
                .andExpect(jsonPath("$.unverifiedFindings").value(2))
                .andExpect(jsonPath("$.comparison.result").value("YOU_PAY_MORE"))
                .andExpect(jsonPath("$.comparison.difference").value("4.99"))
                .andExpect(jsonPath("$.domainsVersion").value("official-domains-v1-draft"));
        mvc.perform(get(path(otherSub)).with(TestUsers.as(other)))
                .andExpect(jsonPath("$.comparison.result").value("SAME"));

        var run = jdbc.sql("""
                        SELECT user_id, status, model_id FROM agent_runs WHERE agent_role = 'RESEARCH'
                           AND input_ref = (SELECT 'research_lookups:' || id FROM research_lookups WHERE provider_name = :p)""")
                .param("p", provider).query().singleRow();
        assertThat(run.get("user_id")).isNull();
        assertThat(run).containsEntry("status", "SUCCEEDED").containsEntry("model_id", "openai/gpt-oss-120b");

        // The orchestrator recorded one PRICE_CHECK run, for the user who started the lookup only.
        assertThat(priceCheckRun(user)).containsEntry("status", "COMPLETED").containsEntry("outcome", "COMPLETED")
                .containsEntry("attempts", 1);
        assertThat(jdbc.sql("SELECT count(*) FROM workflow_runs WHERE user_id = :u").param("u", other)
                .query(Integer.class).single()).isZero();
    }

    private java.util.Map<String, Object> priceCheckRun(UUID owner) {
        return jdbc.sql("""
                        SELECT r.status, r.outcome, s.attempts FROM workflow_runs r JOIN workflow_steps s ON s.run_id = r.id
                         WHERE r.user_id = :u AND r.workflow = 'PRICE_CHECK'""")
                .param("u", owner).query().singleRow();
    }

    @Test
    void aFreshAnswerIsReusedAndAnOldOneCanBeCheckedAgain() throws Exception {
        UUID sub = subscription(user, "Duo", "60");
        mvc.perform(post(path(sub)).with(TestUsers.as(user)));
        answer("COMPLETED", List.of(finding("Premium Duo", "60", true, true)));
        worker.processDue();

        mvc.perform(post(path(sub)).with(TestUsers.as(user))).andExpect(jsonPath("$.status").value("DONE"));
        assertThat(worker.processDue()).isZero();
        verify(client, times(1)).lookup(any());

        jdbc.sql("UPDATE research_lookups SET requested_at = now() - interval '9 days', completed_at = now() - interval '8 days' "
                + "WHERE provider_name = :p").param("p", provider).update();
        jdbc.sql("UPDATE research_findings SET retrieved_at = now() - interval '8 days', expires_at = now() - interval '1 day' "
                + "WHERE lookup_id IN (SELECT id FROM research_lookups WHERE provider_name = :p)").param("p", provider).update();
        mvc.perform(get(path(sub)).with(TestUsers.as(user))).andExpect(jsonPath("$.status").value("EXPIRED"))
                .andExpect(jsonPath("$.officialPrices").isEmpty());
        mvc.perform(post(path(sub)).with(TestUsers.as(user))).andExpect(jsonPath("$.status").value("CHECKING"));
    }

    @Test
    void noVerifiedPriceExpiresAfterADaySoABadSearchDayIsNotKeptForAWeek() throws Exception {
        UUID sub = subscription(user, "Duo", "60");
        mvc.perform(post(path(sub)).with(TestUsers.as(user)));
        answer("COMPLETED", List.of());
        worker.processDue();
        mvc.perform(post(path(sub)).with(TestUsers.as(user))).andExpect(jsonPath("$.status").value("DONE"));

        jdbc.sql("UPDATE research_lookups SET requested_at = now() - interval '26 hours', completed_at = now() - interval '25 hours' "
                + "WHERE provider_name = :p").param("p", provider).update();
        mvc.perform(get(path(sub)).with(TestUsers.as(user))).andExpect(jsonPath("$.status").value("EXPIRED"));
        mvc.perform(post(path(sub)).with(TestUsers.as(user))).andExpect(jsonPath("$.status").value("CHECKING"));
    }

    @Test
    void pricesThatCouldNotBeVerifiedAlsoExpireAfterADay() throws Exception {
        // Seen live: a lookup found 7 prices, none confirmed on its page. The user saw no price, and the
        // answer was kept for a week, so checking again did nothing while a new search found verified prices.
        UUID sub = subscription(user, "Duo", "60");
        mvc.perform(post(path(sub)).with(TestUsers.as(user)));
        answer("COMPLETED", List.of(finding("Premium Duo", "60", true, false), finding("Premium Personnel", "45", true, false)));
        worker.processDue();
        mvc.perform(get(path(sub)).with(TestUsers.as(user))).andExpect(jsonPath("$.status").value("DONE"))
                .andExpect(jsonPath("$.officialPrices").isEmpty())
                .andExpect(jsonPath("$.unverifiedFindings").value(2));
        String checkedAt = jdbc.sql("SELECT completed_at FROM research_lookups WHERE provider_name = :p").param("p", provider)
                .query(java.sql.Timestamp.class).single().toInstant().toString();
        mvc.perform(get(path(sub)).with(TestUsers.as(user)))
                .andExpect(jsonPath("$.expiresAt").value(java.time.Instant.parse(checkedAt).plus(java.time.Duration.ofDays(1)).toString()));

        jdbc.sql("UPDATE research_lookups SET requested_at = now() - interval '26 hours', completed_at = now() - interval '25 hours' "
                + "WHERE provider_name = :p").param("p", provider).update();
        mvc.perform(get(path(sub)).with(TestUsers.as(user))).andExpect(jsonPath("$.status").value("EXPIRED"));
        mvc.perform(post(path(sub)).with(TestUsers.as(user))).andExpect(jsonPath("$.status").value("CHECKING"));
    }

    @Test
    void verifiedPricesAreStillKeptForAWeek() throws Exception {
        UUID sub = subscription(user, "Duo", "60");
        mvc.perform(post(path(sub)).with(TestUsers.as(user)));
        answer("COMPLETED", List.of(finding("Premium Duo", "60", true, true), finding("Premium Personnel", "45", true, false)));
        worker.processDue();
        jdbc.sql("UPDATE research_lookups SET requested_at = now() - interval '6 days', completed_at = now() - interval '6 days' "
                + "WHERE provider_name = :p").param("p", provider).update();
        mvc.perform(post(path(sub)).with(TestUsers.as(user))).andExpect(jsonPath("$.status").value("DONE"))
                .andExpect(jsonPath("$.officialPrices.length()").value(1));
        assertThat(worker.processDue()).isZero();
    }

    @Test
    void theAiServiceDownIsRetriedThenReportedAsFailed() throws Exception {
        UUID sub = subscription(user, "Duo", "60");
        mvc.perform(post(path(sub)).with(TestUsers.as(user)));
        when(client.lookup(any())).thenThrow(new AiServiceException("AI_HTTP_503"));

        for (int attempt = 0; attempt < ResearchWorker.MAX_ATTEMPTS; attempt++) {
            jdbc.sql("UPDATE outbox_events SET available_at = now() - interval '1 hour' WHERE event_type = 'RESEARCH_LOOKUP_REQUESTED' AND processed_at IS NULL")
                    .update();
            worker.processDue();
        }

        mvc.perform(get(path(sub)).with(TestUsers.as(user))).andExpect(jsonPath("$.status").value("FAILED"));
        assertThat(jdbc.sql("SELECT error_code FROM research_lookups WHERE provider_name = :p").param("p", provider)
                .query(String.class).single()).isEqualTo("AI_HTTP_503");
        assertThat(priceCheckRun(user)).containsEntry("status", "FAILED").containsEntry("outcome", "AI_HTTP_503")
                .containsEntry("attempts", ResearchWorker.MAX_ATTEMPTS);
        // A failed check can be started again.
        mvc.perform(post(path(sub)).with(TestUsers.as(user))).andExpect(jsonPath("$.status").value("CHECKING"));
    }

    @Test
    void aRefusedRequestFailsAtOnce() throws Exception {
        UUID sub = subscription(user, "Duo", "60");
        mvc.perform(post(path(sub)).with(TestUsers.as(user)));
        when(client.lookup(any())).thenThrow(new AiServiceException("AI_HTTP_422"));
        worker.processDue();
        mvc.perform(get(path(sub)).with(TestUsers.as(user))).andExpect(jsonPath("$.status").value("FAILED"));
        assertThat(priceCheckRun(user)).containsEntry("status", "FAILED").containsEntry("outcome", "AI_HTTP_422");
        assertThat(worker.processDue()).isZero();
    }

    @Test
    void providersWithoutAnOfficialSiteAreReportedAsNotSupported() throws Exception {
        UUID sub = subscription(user, "Duo", "60");
        mvc.perform(post(path(sub)).with(TestUsers.as(user)));
        when(client.lookup(any())).thenAnswer(call -> new LookupResponse("ai-api-v1", ((LookupRequest) call.getArgument(0)).requestId(),
                "PROVIDER_NOT_SUPPORTED", List.of(), "official-domains-v1-draft", 0, List.of(), null));
        worker.processDue();
        mvc.perform(get(path(sub)).with(TestUsers.as(user))).andExpect(jsonPath("$.status").value("NOT_SUPPORTED"))
                .andExpect(jsonPath("$.comparison").isEmpty());
        mvc.perform(post(path(sub)).with(TestUsers.as(user))).andExpect(jsonPath("$.status").value("NOT_SUPPORTED"));
        verify(client, times(1)).lookup(any());
    }

    @Test
    void newChecksAreRateLimitedPerUser() throws Exception {
        for (int i = 0; i < 10; i++) {
            jdbc.sql("""
                            INSERT INTO research_lookups (provider, provider_name, country, status, requested_by, completed_at)
                            VALUES (:p, :p, 'MA', 'FAILED', :u, now())""")
                    .param("p", "ratelimit" + i + provider.toLowerCase()).param("u", user).update();
        }
        UUID sub = subscription(user, "Duo", "60");
        mvc.perform(post(path(sub)).with(TestUsers.as(user))).andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.type").value("https://fortis.app/problems/rate-limited"));
        verify(client, never()).lookup(any());
    }

    @Test
    @SuppressWarnings("unchecked")
    void theChatbotToolGivesOnlyVerifiedPricesOfTheUsersOwnSubscription() throws Exception {
        UUID sub = subscription(user, "Premium Personnel", "45");
        var before = chatTools.run(user, com.fortis.chat.ChatTools.RESEARCH_PLAN_OPTIONS, java.util.Map.of("subscription_id", sub.toString()));
        assertThat(before).containsEntry("checkStatus", "NOT_CHECKED");
        assertThat((List<?>) before.get("verifiedOfficialPrices")).isEmpty();

        mvc.perform(post(path(sub)).with(TestUsers.as(user)));
        answer("COMPLETED", List.of(finding("Premium Personnel", "45", true, true), finding("Premium Personnel", "30", false, false)));
        worker.processDue();

        var after = chatTools.run(user, com.fortis.chat.ChatTools.RESEARCH_PLAN_OPTIONS, java.util.Map.of("subscription_id", sub.toString()));
        var prices = (List<java.util.Map<String, Object>>) after.get("verifiedOfficialPrices");
        assertThat(prices).hasSize(1);
        assertThat(prices.get(0)).containsEntry("amount", "45").containsEntry("source", "www.synthfy.example")
                .containsEntry("isUsersPlan", true);
        assertThat((java.util.Map<String, Object>) after.get("comparison")).containsEntry("result", "SAME");

        UUID stranger = TestUsers.create(jdbc);
        assertThat(chatTools.run(stranger, com.fortis.chat.ChatTools.RESEARCH_PLAN_OPTIONS, java.util.Map.of("subscription_id", sub.toString())))
                .containsEntry("error", "NOT_FOUND");
        assertThat(chatTools.run(user, com.fortis.chat.ChatTools.RESEARCH_PLAN_OPTIONS, java.util.Map.of("subscription_id", "x")))
                .containsKey("error");
    }

    @Test
    void anotherUsersSubscriptionIsNotFound() throws Exception {
        UUID sub = subscription(user, "Duo", "60");
        UUID stranger = TestUsers.create(jdbc);
        mvc.perform(get(path(sub)).with(TestUsers.as(stranger))).andExpect(status().isNotFound());
        mvc.perform(post(path(sub)).with(TestUsers.as(stranger))).andExpect(status().isNotFound());
        mvc.perform(get(path(sub))).andExpect(status().isUnauthorized());
    }
}
