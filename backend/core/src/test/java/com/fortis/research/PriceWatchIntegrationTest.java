package com.fortis.research;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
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
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import com.fortis.orchestration.Workflows;
import com.fortis.support.IntegrationTest;
import com.fortis.support.TestUsers;

/**
 * The official price watch end to end, real PostgreSQL, FAKE Research Agent (ResearchClient mocked): the scheduler
 * starts a PRICE_CHECK run, the worker stores the new prices, and only users on the changed plan get one notice.
 * Provider names are synthetic and unique per test; prices are made up.
 */
@IntegrationTest
class PriceWatchIntegrationTest {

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

    @MockitoBean
    private ResearchClient client;

    private String provider;
    private String key;

    @BeforeEach
    void setUp() {
        provider = "Watchfy" + UUID.randomUUID().toString().substring(0, 8).chars()
                .mapToObj(c -> String.valueOf((char) ('a' + Character.digit(c, 16))))
                .collect(java.util.stream.Collectors.joining());
        key = ResearchService.providerKey(provider);
        jdbc.sql("UPDATE outbox_events SET processed_at = now() WHERE event_type = 'RESEARCH_LOOKUP_REQUESTED' AND processed_at IS NULL")
                .update();
        com.fortis.support.VatTestState.answeredJustNow(jdbc); // not about VAT (VatIntegrationTest is)
    }

    private UUID subscription(UUID owner, String plan, String amount, String state) {
        UUID merchant = jdbc.sql("""
                        INSERT INTO merchants (normalized_name) VALUES (:n)
                        ON CONFLICT (normalized_name) DO UPDATE SET normalized_name = EXCLUDED.normalized_name RETURNING id""")
                .param("n", provider).query(UUID.class).single();
        return jdbc.sql("""
                        INSERT INTO subscriptions (user_id, merchant_id, plan, state, amount, currency, billing_cycle)
                        VALUES (:u, :m, :p, :s, CAST(:a AS numeric), 'MAD', 'MONTHLY') RETURNING id""")
                .param("u", owner).param("m", merchant).param("p", plan).param("s", state).param("a", amount)
                .query(UUID.class).single();
    }

    private void officialPrices(Map<String, String> pricesByPlan) {
        List<LookupResponse.Finding> findings = pricesByPlan.entrySet().stream()
                .map(e -> new LookupResponse.Finding(e.getKey(), e.getValue(), "MAD", "MONTHLY", "UNKNOWN",
                        "https://www.watchfy.example/ma/plans", "www.watchfy.example", true, true,
                        e.getKey() + " " + e.getValue() + " MAD/mois"))
                .toList();
        doAnswer(call -> {
            LookupRequest request = call.getArgument(0);
            return new LookupResponse("ai-api-v1", request.requestId(), "COMPLETED", findings, "official-domains-v1-draft", 2,
                    List.of(), new LookupResponse.Agent("openai/gpt-oss-120b", "price-lookup-prompt-v1", "price-lookup-0.1.0", 5000));
        }).when(client).lookup(any());
    }

    /** Moves every check of this provider {@code days} into the past, as if a week went by. */
    private void age(int days) {
        jdbc.sql("""
                        UPDATE research_lookups SET requested_at = requested_at - make_interval(days => :d),
                               completed_at = completed_at - make_interval(days => :d) WHERE provider = :p""")
                .param("d", days).param("p", key).update();
        jdbc.sql("""
                        UPDATE research_findings SET retrieved_at = retrieved_at - make_interval(days => :d),
                               verified_at = verified_at - make_interval(days => :d) WHERE provider = :p""")
                .param("d", days).param("p", key).update();
    }

    private PriceWatchScheduler scheduler(int maxPerDay) {
        return new PriceWatchScheduler(repository, workflows, clock, vat, "MA", Duration.ofDays(7), Duration.ofDays(1), maxPerDay);
    }

    private List<ResearchRepository.WatchedProvider> mine() {
        return repository.watchedProviders().stream().filter(p -> p.merchant().equals(provider)).toList();
    }

    private List<Map<String, Object>> priceNotices(UUID user) {
        return jdbc.sql("""
                        SELECT payload->>'title' AS title, payload->>'body' AS body, payload->>'subscriptionId' AS subscription,
                               payload->>'oldAmount' AS old_amount, payload->>'newAmount' AS new_amount,
                               payload->>'sourceUrl' AS source, delivery_status
                          FROM notifications WHERE user_id = :u AND type = 'PRICE_CHANGE'""")
                .param("u", user).query().listOfRows();
    }

    @Test
    void theWatchRechecksAWeekOldPriceAndTellsOnlyTheUsersOnTheChangedPlanOnce() throws Exception {
        UUID personal = TestUsers.create(jdbc);
        UUID personalSub = subscription(personal, "Premium Personnel", "45", "CONFIRMED_BILLING");
        UUID duo = TestUsers.create(jdbc);
        UUID duoSub = subscription(duo, "Premium Duo", "60", "CONFIRMED_BILLING");
        UUID ended = TestUsers.create(jdbc);
        subscription(ended, "Premium Personnel", "45", "CANCELLED_CONFIRMED");

        // First check, started by a user: nothing to compare with yet.
        officialPrices(Map.of("Premium Personnel", "45", "Premium Duo", "60"));
        mvc.perform(post("/v1/subscriptions/" + personalSub + "/price-check").with(TestUsers.as(personal)))
                .andExpect(status().isAccepted());
        assertThat(worker.processDue()).isEqualTo(1);
        assertThat(priceNotices(personal)).isEmpty();

        // Same day: the price is fresh, the watch starts nothing.
        assertThat(scheduler(20).watch(mine())).isZero();

        // A week later the watch checks again by itself.
        age(8);
        assertThat(scheduler(20).watch(mine())).isEqualTo(1);
        assertThat(scheduler(20).watch(mine())).as("already queued").isZero();
        var queued = jdbc.sql("SELECT requested_by, status FROM research_lookups WHERE provider = :p AND status = 'QUEUED'")
                .param("p", key).query().singleRow();
        assertThat(queued.get("requested_by")).as("never counts against a user's own limit").isNull();
        var run = jdbc.sql("""
                        SELECT r.trigger FROM workflow_runs r JOIN research_lookups l ON l.id = r.subject_id
                         WHERE l.provider = :p AND l.status = 'QUEUED' AND r.workflow = 'PRICE_CHECK'""")
                .param("p", key).query(String.class).single();
        assertThat(run).isEqualTo("WATCH");

        officialPrices(Map.of("Premium Personnel", "49", "Premium Duo", "60"));
        assertThat(worker.processDue()).isEqualTo(1);

        var notices = priceNotices(personal);
        assertThat(notices).hasSize(1);
        assertThat(notices.get(0)).containsEntry("title", "Official price went up")
                .containsEntry("subscription", personalSub.toString())
                .containsEntry("old_amount", "45").containsEntry("new_amount", "49")
                .containsEntry("source", "https://www.watchfy.example/ma/plans")
                .containsEntry("delivery_status", "SUPPRESSED");
        assertThat((String) notices.get(0).get("body"))
                .contains("changed the official price of Premium Personnel (monthly) in Morocco: 45.00 MAD → 49.00 MAD")
                .contains("Source: www.watchfy.example").endsWith("your own bill may differ.");
        assertThat(priceNotices(duo)).as("Duo did not change").isEmpty();
        assertThat(priceNotices(ended)).as("cancelled subscriptions are not told").isEmpty();

        // The price check shows the change to its user only.
        mvc.perform(get("/v1/subscriptions/" + personalSub + "/price-check").with(TestUsers.as(personal)))
                .andExpect(jsonPath("$.latestChange.oldAmount").value("45"))
                .andExpect(jsonPath("$.latestChange.newAmount").value("49"))
                .andExpect(jsonPath("$.latestChange.plan").value("Premium Personnel"));
        mvc.perform(get("/v1/subscriptions/" + duoSub + "/price-check").with(TestUsers.as(duo)))
                .andExpect(jsonPath("$.latestChange").doesNotExist());

        // Another week, same price: no second notice.
        age(8);
        assertThat(scheduler(20).watch(mine())).isEqualTo(1);
        assertThat(worker.processDue()).isEqualTo(1);
        assertThat(priceNotices(personal)).hasSize(1);
    }

    @Test
    void aCheckThatMissedThePlanDoesNotHideTheChange() throws Exception {
        // Three watch checks of one provider on the same real day: a job key made of the date would have left the
        // second one QUEUED forever (the outbox ignores a repeated key). The key is now the lookup id.
        UUID user = TestUsers.create(jdbc);
        UUID sub = subscription(user, "Premium Personnel", "45", "CONFIRMED_BILLING");
        officialPrices(Map.of("Premium Personnel", "45", "Premium Duo", "60"));
        mvc.perform(post("/v1/subscriptions/" + sub + "/price-check").with(TestUsers.as(user))).andExpect(status().isAccepted());
        worker.processDue();
        age(8);
        officialPrices(Map.of("Premium Duo", "60")); // the Personnel page did not load this time
        scheduler(20).watch(mine());
        worker.processDue();
        assertThat(priceNotices(user)).isEmpty();
        age(8);
        officialPrices(Map.of("Premium Personnel", "52", "Premium Duo", "60"));
        scheduler(20).watch(mine());
        worker.processDue();
        assertThat(priceNotices(user)).singleElement().satisfies(n -> {
            assertThat(n).containsEntry("old_amount", "45").containsEntry("new_amount", "52");
        });
    }

    @Test
    void anEmptyCheckOfAProviderThatHadPricesIsRetriedTheNextDayNotAWeekLater() throws Exception {
        UUID user = TestUsers.create(jdbc);
        UUID sub = subscription(user, "Premium Personnel", "45", "CONFIRMED_BILLING");
        officialPrices(Map.of("Premium Personnel", "45"));
        mvc.perform(post("/v1/subscriptions/" + sub + "/price-check").with(TestUsers.as(user))).andExpect(status().isAccepted());
        worker.processDue();
        age(8);
        officialPrices(Map.of()); // a bad search day: no verified price
        assertThat(scheduler(20).watch(mine())).isEqualTo(1);
        worker.processDue();
        assertThat(scheduler(20).watch(mine())).as("same day").isZero();
        age(2);
        assertThat(scheduler(20).watch(mine())).as("a day later, not a week").isEqualTo(1);
    }

    @Test
    void aProviderThatNeverHadAVerifiedPriceIsAskedOnlyWeekly() throws Exception {
        UUID user = TestUsers.create(jdbc);
        UUID sub = subscription(user, "Premium", "45", "CONFIRMED_BILLING");
        officialPrices(Map.of());
        mvc.perform(post("/v1/subscriptions/" + sub + "/price-check").with(TestUsers.as(user))).andExpect(status().isAccepted());
        worker.processDue();
        age(2);
        assertThat(scheduler(20).watch(mine())).isZero();
        age(6);
        assertThat(scheduler(20).watch(mine())).isEqualTo(1);
    }

    @Test
    void theWatchStartsAtMostTheDailyLimitLongestUncheckedFirst() {
        UUID user = TestUsers.create(jdbc);
        subscription(user, "Premium", "45", "CONFIRMED_BILLING");
        String first = provider;
        String firstKey = key;
        setUp(); // a second synthetic provider
        subscription(user, "Premium", "45", "CONFIRMED_BILLING");
        var both = repository.watchedProviders().stream()
                .filter(p -> p.merchant().equals(first) || p.merchant().equals(provider)).toList();
        assertThat(both).hasSize(2);

        assertThat(scheduler(1).watch(both)).isEqualTo(1);
        assertThat(jdbc.sql("SELECT count(*) FROM research_lookups WHERE provider IN (:a, :b)")
                .param("a", firstKey).param("b", key).query(Integer.class).single()).isEqualTo(1);
        assertThat(scheduler(0).watch(both)).isZero();
    }
}
