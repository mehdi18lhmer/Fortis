package com.fortis.research;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Clock;
import java.time.ZoneOffset;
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

import com.fortis.chat.ChatTools;
import com.fortis.common.ai.AiServiceException;
import com.fortis.support.IntegrationTest;
import com.fortis.support.TestUsers;

/**
 * Provider news end to end (ADR 0018): real PostgreSQL, FAKE Research Agent (ResearchClient mocked). Every article,
 * title, quote and URL is SYNTHETIC test data.
 */
@IntegrationTest
class NewsIntegrationTest {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private NewsWorker worker;

    @Autowired
    private NewsWatchScheduler watch;

    @Autowired
    private NewsRepository news;

    @Autowired
    private Clock clock;

    @Autowired
    private ChatTools chatTools;

    @MockitoBean
    private ResearchClient client;

    private UUID user;
    private String merchant;
    private String key;

    @BeforeEach
    void setUp() {
        user = TestUsers.create(jdbc);
        jdbc.sql("UPDATE outbox_events SET processed_at = now() WHERE event_type = 'NEWS_CHECK_REQUESTED' AND processed_at IS NULL")
                .update();
        // A provider name of letters only, unique per test (news is shared by every subscriber of a provider).
        merchant = "Newsflix" + UUID.randomUUID().toString().replaceAll("[^a-f]", "").substring(0, 6);
        key = merchant.toLowerCase();
    }

    private UUID subscription(UUID owner, String name) {
        UUID m = jdbc.sql("""
                        INSERT INTO merchants (normalized_name) VALUES (:n)
                        ON CONFLICT (normalized_name) DO UPDATE SET normalized_name = EXCLUDED.normalized_name RETURNING id""")
                .param("n", name).query(UUID.class).single();
        return jdbc.sql("""
                        INSERT INTO subscriptions (user_id, merchant_id, plan, state, amount, currency, billing_cycle)
                        VALUES (:u, :m, 'Standard', 'CONFIRMED_BILLING', 80, 'MAD', 'MONTHLY') RETURNING id""")
                .param("u", owner).param("m", m).query(UUID.class).single();
    }

    private String daysAgo(int days) {
        return clock.instant().atOffset(ZoneOffset.UTC).toLocalDate().minusDays(days).toString();
    }

    private NewsResponse.Item item(String path, int daysAgo, String topic) {
        return new NewsResponse.Item(merchant + " " + path, "https://www.reuters.com/" + path, "www.reuters.com", false,
                daysAgo(daysAgo), topic, merchant + " said something about " + path + ".");
    }

    private void answer(List<NewsResponse.Item> items) {
        doAnswer(call -> {
            NewsRequest request = call.getArgument(0);
            return new NewsResponse("ai-api-v1", request.requestId(), items.isEmpty() ? "NO_FINDINGS" : "COMPLETED", items,
                    "news-sources-v1-draft", 2, List.of(),
                    new LookupResponse.Agent("openai/gpt-oss-120b", "news-lookup-prompt-v1", "news-lookup-0.1.0", 9000));
        }).when(client).news(any());
    }

    private int checks() {
        return jdbc.sql("SELECT count(*) FROM news_checks WHERE provider = :p").param("p", key).query(Integer.class).single();
    }

    private void ageChecks(int days) {
        jdbc.sql("""
                        UPDATE news_checks SET requested_at = requested_at - make_interval(days => :d),
                               completed_at = completed_at - make_interval(days => :d) WHERE provider = :p""")
                .param("d", days).param("p", key).update();
    }

    @Test
    void aUsersCheckRunsAsANewsCheckWorkflowAndShowsOnlyStorableRecentArticlesNewestFirst() throws Exception {
        UUID sub = subscription(user, merchant);
        mvc.perform(get("/v1/subscriptions/" + sub + "/news").with(TestUsers.as(user))).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("NOT_CHECKED")).andExpect(jsonPath("$.items.length()").value(0));
        mvc.perform(post("/v1/subscriptions/" + sub + "/news").with(TestUsers.as(user))).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("CHECKING"));
        // Asking again while it is queued joins it.
        mvc.perform(post("/v1/subscriptions/" + sub + "/news").with(TestUsers.as(user))).andExpect(status().isAccepted());
        assertThat(checks()).isEqualTo(1);

        answer(List.of(
                item("older", 20, "PRICE"),
                item("newer", 2, "FEATURES"),
                item("ancient", 200, "OTHER"),                                     // too old to show
                new NewsResponse.Item(merchant + " x", "http://www.reuters.com/x", "www.reuters.com", false, daysAgo(1),
                        "OTHER", "plain http"),                                      // not https
                new NewsResponse.Item(merchant + " y", "https://evil.example/y", "www.reuters.com", false, daysAgo(1),
                        "OTHER", "site does not match the link"),
                new NewsResponse.Item(merchant + " z", "https://www.reuters.com/z", "www.reuters.com", false, "yesterday",
                        "OTHER", "bad date"),
                new NewsResponse.Item(merchant + " w", "https://www.reuters.com/w", "www.reuters.com", false, daysAgo(1),
                        "GOSSIP", "unknown topic: stored as OTHER")));
        assertThat(worker.processDue()).isEqualTo(1);

        // Only the provider name and the country went to the AI service.
        ArgumentCaptor<NewsRequest> sent = ArgumentCaptor.forClass(NewsRequest.class);
        verify(client).news(sent.capture());
        assertThat(sent.getValue().provider()).isEqualTo(merchant);
        assertThat(sent.getValue().country()).isEqualTo("MA");

        mvc.perform(get("/v1/subscriptions/" + sub + "/news").with(TestUsers.as(user))).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DONE"))
                .andExpect(jsonPath("$.items.length()").value(3))
                .andExpect(jsonPath("$.items[0].title").value(merchant + " w"))
                .andExpect(jsonPath("$.items[0].topic").value("OTHER"))
                .andExpect(jsonPath("$.items[1].url").value("https://www.reuters.com/newer"))
                .andExpect(jsonPath("$.items[1].publishedOn").value(daysAgo(2)))
                .andExpect(jsonPath("$.items[2].topic").value("PRICE"))
                .andExpect(jsonPath("$.sourcesVersion").value("news-sources-v1-draft"));

        // The orchestrator recorded it as its own workflow, and the Research Agent's run was audited.
        String checkId = jdbc.sql("SELECT id::text FROM news_checks WHERE provider = :p").param("p", key).query(String.class).single();
        assertThat(jdbc.sql("SELECT workflow || '/' || trigger || '/' || status FROM workflow_runs WHERE subject_id = CAST(:id AS uuid)")
                .param("id", checkId).query(String.class).single()).isEqualTo("NEWS_CHECK/USER/COMPLETED");
        assertThat(jdbc.sql("SELECT count(*) FROM agent_runs WHERE agent_role = 'RESEARCH' AND input_ref = :r")
                .param("r", "news_checks:" + checkId).query(Integer.class).single()).isEqualTo(1);

        // Fori reads the same articles, with site and date, and is told news is context only.
        Map<String, Object> forChat = chatTools.run(user, ChatTools.GET_SUBSCRIPTION_NEWS, Map.of("subscription_id", sub.toString()));
        assertThat(forChat).containsEntry("checkStatus", "DONE");
        assertThat((List<?>) forChat.get("articles")).hasSize(3);
        assertThat((String) forChat.get("note")).contains("context only");

        // Checked recently: a new request does not search again.
        mvc.perform(post("/v1/subscriptions/" + sub + "/news").with(TestUsers.as(user))).andExpect(status().isAccepted());
        assertThat(checks()).isEqualTo(1);
    }

    @Test
    void anotherUsersSubscriptionIsNotFoundAndChatGetsAnError() throws Exception {
        UUID stranger = TestUsers.create(jdbc);
        UUID theirs = subscription(stranger, merchant);
        mvc.perform(get("/v1/subscriptions/" + theirs + "/news").with(TestUsers.as(user))).andExpect(status().isNotFound());
        mvc.perform(post("/v1/subscriptions/" + theirs + "/news").with(TestUsers.as(user))).andExpect(status().isNotFound());
        assertThat(chatTools.run(user, ChatTools.GET_SUBSCRIPTION_NEWS, Map.of("subscription_id", theirs.toString())))
                .containsEntry("error", "NOT_FOUND");
        assertThat(checks()).isZero();
    }

    @Test
    void aFailedCheckKeepsTheArticlesAlreadyFoundAndCanBeAskedAgain() throws Exception {
        UUID sub = subscription(user, merchant);
        mvc.perform(post("/v1/subscriptions/" + sub + "/news").with(TestUsers.as(user))).andExpect(status().isAccepted());
        answer(List.of(item("first", 3, "PLANS")));
        worker.processDue();
        ageChecks(4);

        mvc.perform(post("/v1/subscriptions/" + sub + "/news").with(TestUsers.as(user))).andExpect(status().isAccepted());
        doThrow(new AiServiceException("AI_HTTP_422")).when(client).news(any()); // refused: FAILED at once
        worker.processDue();
        mvc.perform(get("/v1/subscriptions/" + sub + "/news").with(TestUsers.as(user))).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.items[0].url").value("https://www.reuters.com/first"));
        mvc.perform(post("/v1/subscriptions/" + sub + "/news").with(TestUsers.as(user))).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("CHECKING"));
    }

    @Test
    void groqsDailyLimitMakesTheWorkerWaitWhatTheAiServiceSaysNotAMinute() throws Exception {
        UUID sub = subscription(user, merchant);
        mvc.perform(post("/v1/subscriptions/" + sub + "/news").with(TestUsers.as(user))).andExpect(status().isAccepted());
        doThrow(new AiServiceException("AI_HTTP_429", null, java.time.Duration.ofSeconds(3600))).when(client).news(any());
        worker.processDue();
        java.time.Instant next = jdbc.sql("""
                        SELECT available_at FROM outbox_events WHERE event_type = 'NEWS_CHECK_REQUESTED' AND processed_at IS NULL
                         ORDER BY created_at DESC LIMIT 1""").query(java.sql.Timestamp.class).single().toInstant();
        assertThat(next).isAfter(clock.instant().plus(java.time.Duration.ofMinutes(59)));
        // Still queued (not FAILED): the check runs again when the day's budget is back. The app is told it waits.
        assertThat(news.latest(key, "MA").orElseThrow().status()).isEqualTo("QUEUED");
        mvc.perform(get("/v1/subscriptions/" + sub + "/news").with(TestUsers.as(user)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("WAITING"));

        // A wait for the daily budget is not a failed attempt: more waits than MAX_ATTEMPTS still leave it queued.
        for (int wait = 0; wait < NewsWorker.MAX_ATTEMPTS + 1; wait++) {
            // (A minute back: the database clock can run slightly ahead of the JVM's.)
            jdbc.sql("""
                            UPDATE outbox_events SET available_at = now() - interval '1 minute'
                             WHERE event_type = 'NEWS_CHECK_REQUESTED' AND processed_at IS NULL""").update();
            assertThat(worker.processDue()).isEqualTo(1);
        }
        assertThat(jdbc.sql("""
                        SELECT retry_count FROM outbox_events WHERE event_type = 'NEWS_CHECK_REQUESTED' AND processed_at IS NULL""")
                .query(Integer.class).single()).isZero();
        assertThat(news.latest(key, "MA").orElseThrow().status()).isEqualTo("QUEUED");

        // ...but never forever: after a day of waiting, the check is given up and shown as failed.
        jdbc.sql("""
                        UPDATE outbox_events SET available_at = now() - interval '1 minute', created_at = now() - interval '25 hours'
                         WHERE event_type = 'NEWS_CHECK_REQUESTED' AND processed_at IS NULL""").update();
        assertThat(worker.processDue()).isEqualTo(1);
        assertThat(news.latest(key, "MA").orElseThrow().status()).isEqualTo("FAILED");
        assertThat(jdbc.sql("SELECT count(*) FROM outbox_events WHERE event_type = 'NEWS_CHECK_REQUESTED' AND processed_at IS NULL")
                .query(Long.class).single()).isZero();

        assertThat(ResearchWorker.quotaWait(new AiServiceException("AI_HTTP_429", null, java.time.Duration.ofSeconds(10))))
                .isEqualTo(java.time.Duration.ofMinutes(5));
        assertThat(ResearchWorker.quotaWait(new AiServiceException("AI_HTTP_429", null, java.time.Duration.ofDays(2))))
                .isEqualTo(java.time.Duration.ofHours(6));
        assertThat(ResearchWorker.quotaWait(new AiServiceException("AI_HTTP_429"))).isEqualTo(java.time.Duration.ofMinutes(30));
        assertThat(ResearchWorker.quotaWait(new AiServiceException("AI_HTTP_503"))).isZero();
    }

    @Test
    void newChecksAreRateLimitedPerUser() throws Exception {
        for (int i = 0; i < 5; i++) {
            UUID sub = subscription(user, merchant + "x" + "abcde".charAt(i));
            mvc.perform(post("/v1/subscriptions/" + sub + "/news").with(TestUsers.as(user))).andExpect(status().isAccepted());
        }
        UUID sixth = subscription(user, merchant + "xf");
        mvc.perform(post("/v1/subscriptions/" + sixth + "/news").with(TestUsers.as(user)))
                .andExpect(status().isTooManyRequests());
    }

    @Test
    void theDailyWatchStartsDueChecksOnceAWeekWithoutAUserLimit() {
        subscription(user, merchant);
        var providers = List.of(new ResearchRepository.WatchedProvider(merchant, user),
                new ResearchRepository.WatchedProvider(merchant, user)); // same provider twice: one check
        assertThat(watch.watch(providers)).isEqualTo(1);
        assertThat(watch.watch(providers)).isZero(); // queued: nothing more
        assertThat(jdbc.sql("SELECT requested_by FROM news_checks WHERE provider = :p").param("p", key)
                .query(UUID.class).optional()).isEmpty();
        assertThat(jdbc.sql("""
                        SELECT r.trigger FROM workflow_runs r JOIN news_checks n ON n.id = r.subject_id WHERE n.provider = :p""")
                .param("p", key).query(String.class).single()).isEqualTo("WATCH");

        answer(List.of());
        worker.processDue();
        assertThat(news.latest(key, "MA").orElseThrow().status()).isEqualTo("NO_FINDINGS");
        ageChecks(6);
        assertThat(watch.watch(providers)).isZero();
        ageChecks(2);
        assertThat(watch.watch(providers)).isEqualTo(1);
    }

    @Test
    void anUnsendableNameIsNeverSearched() throws Exception {
        UUID sub = subscription(user, "VAT"); // reduces to the reserved VAT key (ADR 0017)
        mvc.perform(post("/v1/subscriptions/" + sub + "/news").with(TestUsers.as(user))).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("NOT_SUPPORTED"));
        verify(client, never()).news(any());
    }

    @Test
    void oldChecksAreRemovedWithTheirArticles() {
        assertThat(watch.watch(List.of(new ResearchRepository.WatchedProvider(merchant, user)))).isEqualTo(1);
        answer(List.of(item("kept", 1, "OTHER")));
        worker.processDue();
        ageChecks(181);
        news.deleteFinishedBefore(clock.instant().minus(java.time.Duration.ofDays(180)));
        assertThat(checks()).isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM news_items WHERE provider = :p").param("p", key).query(Integer.class).single())
                .isZero();
    }
}
