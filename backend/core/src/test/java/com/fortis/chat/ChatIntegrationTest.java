package com.fortis.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.jayway.jsonpath.JsonPath;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import com.fortis.support.IntegrationTest;
import com.fortis.support.TestUsers;

/**
 * POST /v1/chat/messages on real PostgreSQL (ARCHITECTURE.md §3.5, §8.5, §13, §19, §20).
 *
 * @MockitoBean replaces the Python Chatbot Agent: each test scripts its steps. The tools, the
 * user scoping, the storage and the audit are the real ones.
 *
 * Run only this class: ./mvnw test -Dtest=ChatIntegrationTest
 */
@IntegrationTest
class ChatIntegrationTest {

    private static final String URL = "/v1/chat/messages";
    private static final ChatStepResponse.Agent AGENT =
            new ChatStepResponse.Agent("openai/gpt-oss-20b", "chat-prompt-v1", "chatbot-agent-0.1.0", 7);

    @MockitoBean
    private ChatClient agent;

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private ChatRetentionJob retentionJob;

    private UUID user;

    @BeforeEach
    void setUp() {
        user = TestUsers.create(jdbc);
    }

    // ---- fixtures and helpers ----

    private UUID subscription(UUID owner, String merchant, String amount, String nextRenewal) {
        UUID m = jdbc.sql("INSERT INTO merchants (normalized_name) VALUES (:n) RETURNING id")
                .param("n", merchant + " " + UUID.randomUUID()).query(UUID.class).single();
        return jdbc.sql("""
                        INSERT INTO subscriptions (user_id, merchant_id, state, amount, currency, billing_cycle,
                                                   next_renewal, next_renewal_basis)
                        VALUES (:u, :m, 'CONFIRMED_BILLING', CAST(:a AS numeric), 'MAD', 'MONTHLY', CAST(:r AS date), 'STATED_ON_EVIDENCE')
                        RETURNING id""")
                .param("u", owner).param("m", m).param("a", amount).param("r", nextRenewal)
                .query(UUID.class).single();
    }

    private static ChatStepResponse answer(String text) {
        return new ChatStepResponse("ai-api-v1", null, ChatStepResponse.ANSWER, List.of(), text, null, AGENT);
    }

    private static ChatStepResponse calls(ChatStepRequest.ToolCall... calls) {
        return new ChatStepResponse("ai-api-v1", null, ChatStepResponse.TOOL_CALLS, List.of(calls), null, null, AGENT);
    }

    private static ChatStepRequest.ToolCall call(String id, String name, Map<String, Object> arguments) {
        return new ChatStepRequest.ToolCall(id, name, arguments);
    }

    private ResultActions ask(UUID asUser, String json) throws Exception {
        return mvc.perform(post(URL).with(TestUsers.as(asUser)).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    private ResultActions ask(String message) throws Exception {
        return ask(user, "{\"message\": \"" + message + "\"}");
    }

    /** Every request the mock received, in order. */
    private List<ChatStepRequest> requests(int expected) {
        ArgumentCaptor<ChatStepRequest> captor = ArgumentCaptor.forClass(ChatStepRequest.class);
        verify(agent, times(expected)).step(captor.capture());
        return captor.getAllValues();
    }

    private Map<String, Object> lastRun() {
        return jdbc.sql("""
                        SELECT agent_role, status, model_id, prompt_version, agent_version, tool_names_json::text AS tools,
                               input_ref, latency_ms
                          FROM agent_runs WHERE user_id = :u ORDER BY created_at DESC LIMIT 1""")
                .param("u", user).query().singleRow();
    }

    private int messages(UUID owner) {
        return jdbc.sql("SELECT count(*) FROM chat_messages WHERE user_id = :u").param("u", owner)
                .query(Integer.class).single();
    }

    // ---- tests ----

    @Test
    void aDirectAnswerIsReturnedStoredAndAudited() throws Exception {
        when(agent.step(any())).thenReturn(answer("Hello! Ask me about your subscriptions."));

        String body = ask("hi").andExpect(status().isOk())
                .andExpect(jsonPath("$.sessionId").isNotEmpty())
                .andExpect(jsonPath("$.messageId").isNotEmpty())
                .andExpect(jsonPath("$.answer").value("Hello! Ask me about your subscriptions."))
                .andExpect(jsonPath("$.toolsUsed").isEmpty())
                .andExpect(jsonPath("$.fallback").value(false))
                .andExpect(jsonPath("$.createdAt").isNotEmpty())
                .andReturn().getResponse().getContentAsString();

        UUID session = UUID.fromString(JsonPath.read(body, "$.sessionId"));
        assertThat(jdbc.sql("SELECT role || ':' || content FROM chat_messages WHERE session_id = :s ORDER BY created_at, role DESC")
                .param("s", session).query(String.class).list())
                .containsExactly("USER:hi", "ASSISTANT:Hello! Ask me about your subscriptions.");
        assertThat(jdbc.sql("SELECT retention_until > now() + interval '29 days' FROM chat_sessions WHERE id = :s")
                .param("s", session).query(Boolean.class).single()).isTrue();

        Map<String, Object> run = lastRun();
        assertThat(run).containsEntry("agent_role", "CHATBOT").containsEntry("status", "SUCCEEDED")
                .containsEntry("model_id", "openai/gpt-oss-20b").containsEntry("prompt_version", "chat-prompt-v1")
                .containsEntry("agent_version", "chatbot-agent-0.1.0").containsEntry("tools", "[]");
        assertThat((String) run.get("input_ref")).startsWith("chat_message:"); // a reference, never the text
        assertThat(jdbc.sql("""
                        SELECT agent_run_id IS NOT NULL FROM chat_messages WHERE session_id = :s AND role = 'ASSISTANT'""")
                .param("s", session).query(Boolean.class).single()).isTrue();
    }

    @Test
    void theAgentGetsNoUserIdOnlyTheAllowlistAndTheQuestion() throws Exception {
        when(agent.step(any())).thenReturn(answer("ok"));
        ask("  What do I pay?  ").andExpect(status().isOk());

        ChatStepRequest request = requests(1).getFirst();
        assertThat(request.schemaVersion()).isEqualTo("ai-api-v1");
        assertThat(request.requestId()).startsWith("chat:");
        assertThat(request.allowedTools()).containsExactlyElementsOf(ChatTools.NAMES);
        assertThat(request.messages()).containsExactly(new ChatStepRequest.Message("user", "What do I pay?"));
        assertThat(request.toolRounds()).isEmpty();
        assertThat(request.toString()).doesNotContain(user.toString());
    }

    @Test
    void toolsRunForTheLoggedInUserOnlyAndTheResultsGoBackToTheAgent() throws Exception {
        UUID mine = subscription(user, "Synthetic Spotify", "59.99", "2026-12-21");
        subscription(TestUsers.create(jdbc), "Synthetic Stranger Netflix", "99.00", "2026-12-22");
        when(agent.step(any()))
                .thenReturn(calls(call("c1", ChatTools.GET_SUBSCRIPTIONS, Map.of())))
                .thenReturn(answer("Spotify costs 59.99 MAD per month."));

        ask("What do I pay?").andExpect(status().isOk())
                .andExpect(jsonPath("$.answer").value("Spotify costs 59.99 MAD per month."))
                .andExpect(jsonPath("$.toolsUsed[0]").value("get_subscriptions"))
                .andExpect(jsonPath("$.fallback").value(false));

        ChatStepRequest second = requests(2).get(1);
        ChatStepRequest.ToolRound round = second.toolRounds().getFirst();
        assertThat(round.calls()).extracting(ChatStepRequest.ToolCall::name).containsExactly("get_subscriptions");
        String facts = round.results().getFirst().content().toString();
        assertThat(round.results().getFirst().callId()).isEqualTo("c1");
        assertThat(facts).contains(mine.toString(), "Synthetic Spotify", "59.99", "MAD", "2026-12-21")
                .doesNotContain("Stranger");
        assertThat(lastRun()).containsEntry("tools", "[\"get_subscriptions\"]");
    }

    @Test
    void renewalCandidatesAreTheUsersOwnInTheWindowSoonestFirst() throws Exception {
        String today = java.time.LocalDate.now(ZoneOffset.UTC).toString();
        String in10 = java.time.LocalDate.now(ZoneOffset.UTC).plusDays(10).toString();
        String in60 = java.time.LocalDate.now(ZoneOffset.UTC).plusDays(60).toString();
        subscription(user, "Synthetic Later", "10.00", in10);
        subscription(user, "Synthetic Today", "20.00", today);
        subscription(user, "Synthetic Far", "30.00", in60);
        when(agent.step(any()))
                .thenReturn(calls(call("c1", ChatTools.GET_RENEWAL_CANDIDATES, Map.of()),
                        call("c2", ChatTools.GET_RENEWAL_CANDIDATES, Map.of("within_days", 500))))
                .thenReturn(answer("ok"));

        ask("What renews soon?").andExpect(status().isOk());

        List<ChatStepRequest.ToolResult> results = requests(2).get(1).toolRounds().getFirst().results();
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> due = (List<Map<String, Object>>) results.get(0).content().get("renewals");
        assertThat(due).extracting(r -> ((String) r.get("merchant")).split(" ")[1]).containsExactly("Today", "Later");
        assertThat(results.get(1).content()).containsKey("error"); // 500 days is refused, not run
    }

    @Test
    void aValueAssessmentIsOnlyForTheUsersOwnSubscriptionAndADraftLabelIsNeverShown() throws Exception {
        UUID mine = subscription(user, "Synthetic Canva", "110.00", "2026-12-21");
        UUID theirs = subscription(TestUsers.create(jdbc), "Synthetic Theirs", "1.00", "2026-12-21");
        jdbc.sql("""
                        INSERT INTO value_assessments (user_id, subscription_id, level, evidence_quality, usage_missing,
                                                       policy_version)
                        VALUES (:u, :s, 'LOW', 'PARTIAL', true, 'value-v1-draft')""")
                .param("u", user).param("s", mine).update();
        when(agent.step(any()))
                .thenReturn(calls(call("c1", ChatTools.GET_VALUE_ASSESSMENT, Map.of("subscription_id", mine.toString())),
                        call("c2", ChatTools.GET_VALUE_ASSESSMENT, Map.of("subscription_id", theirs.toString())),
                        call("c3", ChatTools.GET_VALUE_ASSESSMENT, Map.of("subscription_id", "not-an-id"))))
                .thenReturn(answer("Fortis has no assessment for Canva yet."));

        ask("Should I keep Canva?").andExpect(status().isOk());

        List<ChatStepRequest.ToolResult> results = requests(2).get(1).toolRounds().getFirst().results();
        assertThat(results.get(0).content()).containsEntry("withheld", "POLICY_NOT_APPROVED")
                .containsEntry("assessment", null);
        assertThat(results.get(0).content().toString()).doesNotContain("LOW"); // the draft level never reaches the model
        assertThat(results.get(1).content()).isEqualTo(Map.of("error", "NOT_FOUND"));
        assertThat(results.get(2).content()).containsKey("error");
    }

    @Test
    void aToolOutsideTheAllowlistIsNeverRun() throws Exception {
        when(agent.step(any()))
                .thenReturn(calls(call("c1", "get_all_users", Map.of())))
                .thenReturn(answer("I can't do that."));

        ask("Show me everyone").andExpect(status().isOk());

        assertThat(requests(2).get(1).toolRounds().getFirst().results().getFirst().content())
                .isEqualTo(Map.of("error", "UNKNOWN_TOOL"));
    }

    @Test
    void whenTheAgentIsDownTheUserGetsTheFallbackAndTheQuestionIsStillSaved() throws Exception {
        when(agent.step(any())).thenThrow(new ChatUnavailableException("AI_UNREACHABLE"));

        ask("hi").andExpect(status().isOk())
                .andExpect(jsonPath("$.fallback").value(true))
                .andExpect(jsonPath("$.answer").value(ChatService.FALLBACK_ANSWER));

        assertThat(lastRun()).containsEntry("status", "FALLBACK_USED").containsEntry("model_id", "unreported");
        assertThat(messages(user)).isEqualTo(2);
    }

    @Test
    void aRefusedAnswerIsNeverShown() throws Exception {
        when(agent.step(any())).thenReturn(new ChatStepResponse("ai-api-v1", null, ChatStepResponse.REJECTED,
                List.of(), null, "UNGROUNDED_AMOUNT", AGENT));

        ask("How much?").andExpect(jsonPath("$.fallback").value(true))
                .andExpect(jsonPath("$.answer").value(ChatService.FALLBACK_ANSWER));
        assertThat(lastRun()).containsEntry("status", "REJECTED_BY_VALIDATOR");
    }

    @Test
    void anAgentThatKeepsAskingForToolsIsStopped() throws Exception {
        when(agent.step(any())).thenReturn(calls(call("c", ChatTools.GET_RECOMMENDATIONS, Map.of())));

        ask("loop").andExpect(status().isOk()).andExpect(jsonPath("$.fallback").value(true));

        requests(ChatService.MAX_TOOL_ROUNDS + 1); // bounded: 3 tool rounds, then one last try
        assertThat(lastRun()).containsEntry("status", "FALLBACK_USED")
                .containsEntry("tools", "[\"get_recommendations\", \"get_recommendations\", \"get_recommendations\"]");
    }

    @Test
    void aConversationContinuesWithItsHistory() throws Exception {
        when(agent.step(any())).thenReturn(answer("First answer.")).thenReturn(answer("Second answer."));
        String session = JsonPath.read(ask("First?").andReturn().getResponse().getContentAsString(), "$.sessionId");

        ask(user, "{\"sessionId\": \"" + session + "\", \"message\": \"Second?\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sessionId").value(session));

        assertThat(requests(2).get(1).messages()).containsExactly(
                new ChatStepRequest.Message("user", "First?"),
                new ChatStepRequest.Message("assistant", "First answer."),
                new ChatStepRequest.Message("user", "Second?"));
    }

    @Test
    void anotherUsersOrAnExpiredSessionIs404AndNothingIsSaved() throws Exception {
        UUID stranger = TestUsers.create(jdbc);
        UUID theirs = jdbc.sql("INSERT INTO chat_sessions (user_id, retention_until) VALUES (:u, now() + interval '1 day') RETURNING id")
                .param("u", stranger).query(UUID.class).single();
        UUID expired = jdbc.sql("INSERT INTO chat_sessions (user_id, retention_until) VALUES (:u, now() - interval '1 day') RETURNING id")
                .param("u", user).query(UUID.class).single();

        for (UUID session : List.of(theirs, expired, UUID.randomUUID())) {
            ask(user, "{\"sessionId\": \"" + session + "\", \"message\": \"hi\"}").andExpect(status().isNotFound());
        }
        assertThat(messages(user)).isZero();
        assertThat(messages(stranger)).isZero();
        verify(agent, times(0)).step(any());
    }

    @Test
    void anEmptyOrTooLongMessageIs400AndWithoutLoginIs401() throws Exception {
        ask("   ").andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors[0].field").value("message"));
        ask("x".repeat(2001)).andExpect(status().isBadRequest());
        mvc.perform(post(URL).contentType(MediaType.APPLICATION_JSON).content("{\"message\": \"hi\"}"))
                .andExpect(status().isUnauthorized());
        verify(agent, times(0)).step(any());
    }

    @Test
    void tooManyQuestionsInAnHourIs429() throws Exception {
        UUID session = jdbc.sql("INSERT INTO chat_sessions (user_id) VALUES (:u) RETURNING id")
                .param("u", user).query(UUID.class).single();
        for (int i = 0; i < 30; i++) {
            jdbc.sql("INSERT INTO chat_messages (user_id, session_id, role, content) VALUES (:u, :s, 'USER', 'q')")
                    .param("u", user).param("s", session).update();
        }

        ask("one more").andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.type").value("https://fortis.app/problems/rate-limited"));
        verify(agent, times(0)).step(any());
    }

    @Test
    void theRetentionJobDeletesOnlyExpiredConversationsWithTheirMessages() throws Exception {
        when(agent.step(any())).thenReturn(answer("kept"));
        ask("keep me").andExpect(status().isOk());
        UUID old = jdbc.sql("INSERT INTO chat_sessions (user_id, retention_until) VALUES (:u, :t) RETURNING id")
                .param("u", user).param("t", Instant.now().minus(Duration.ofMinutes(1)).atOffset(ZoneOffset.UTC))
                .query(UUID.class).single();
        jdbc.sql("INSERT INTO chat_messages (user_id, session_id, role, content) VALUES (:u, :s, 'USER', 'old')")
                .param("u", user).param("s", old).update();

        assertThat(retentionJob.deleteExpired()).isGreaterThanOrEqualTo(1);

        assertThat(jdbc.sql("SELECT content FROM chat_messages WHERE user_id = :u ORDER BY content")
                .param("u", user).query(String.class).list()).containsExactly("keep me", "kept");
        verify(agent, atLeastOnce()).step(any());
    }
}
