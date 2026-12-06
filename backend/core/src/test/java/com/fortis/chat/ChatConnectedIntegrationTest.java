package com.fortis.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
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
 * ADR 0009 on real PostgreSQL: the conversation is kept and shown again, "New chat" deletes it, the
 * assistant reads the other agents' work (pending discoveries, agent activity), and an answer carries
 * buttons chosen by fixed rules, never by the model. The Python agent is a mock; everything else is real.
 *
 * Run only this class: ./mvnw test -Dtest=ChatConnectedIntegrationTest
 */
@IntegrationTest
class ChatConnectedIntegrationTest {

    private static final ChatStepResponse.Agent AGENT =
            new ChatStepResponse.Agent("openai/gpt-oss-20b", "chat-prompt-v5", "chatbot-agent-0.1.0", 7);

    @MockitoBean
    private ChatClient agent;

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JdbcClient jdbc;

    private UUID user;

    @BeforeEach
    void setUp() {
        user = TestUsers.create(jdbc);
    }

    private static ChatStepResponse answer(String text) {
        return new ChatStepResponse("ai-api-v1", null, ChatStepResponse.ANSWER, List.of(), text, null, AGENT);
    }

    private static ChatStepResponse calls(ChatStepRequest.ToolCall... calls) {
        return new ChatStepResponse("ai-api-v1", null, ChatStepResponse.TOOL_CALLS, List.of(calls), null, null, AGENT);
    }

    private ResultActions ask(UUID asUser, String message, String sessionId) throws Exception {
        String body = sessionId == null ? "{\"message\": \"" + message + "\"}"
                : "{\"sessionId\": \"" + sessionId + "\", \"message\": \"" + message + "\"}";
        return mvc.perform(post("/v1/chat/messages").with(TestUsers.as(asUser)).contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    private UUID subscription(String merchant) {
        UUID m = jdbc.sql("INSERT INTO merchants (normalized_name) VALUES (:n) RETURNING id")
                .param("n", merchant + " " + UUID.randomUUID().toString().substring(0, 8)).query(UUID.class).single();
        return jdbc.sql("""
                        INSERT INTO subscriptions (user_id, merchant_id, state, amount, currency, billing_cycle)
                        VALUES (:u, :m, 'CONFIRMED_BILLING', 99, 'MAD', 'MONTHLY') RETURNING id""")
                .param("u", user).param("m", m).query(UUID.class).single();
    }

    private UUID evidence(UUID owner) {
        return jdbc.sql("""
                        INSERT INTO evidence (user_id, source_type, event_type, status, captured_at, evidence_ref)
                        VALUES (:u, 'PASTED_TEXT', 'SUBSCRIPTION_CLAIM', 'EXTRACTED', now(), 'synthetic') RETURNING id""")
                .param("u", owner).query(UUID.class).single();
    }

    private void pendingDiscovery(UUID owner, UUID evidence, String merchant) {
        jdbc.sql("""
                        INSERT INTO discovery_candidates (user_id, evidence_id, proposed_fields_json, quality, extraction_version)
                        VALUES (:u, :e, CAST(:f AS jsonb), 'COMPLETE', 'test')""")
                .param("u", owner).param("e", evidence)
                .param("f", "{\"merchant\":\"" + merchant + "\",\"amount\":\"64.99\",\"currency\":\"MAD\","
                        + "\"billing_cycle\":\"MONTHLY\",\"evidence_quotes\":{\"merchant\":\"Synthetic receipt - " + merchant + "\"}}")
                .update();
    }

    private void run(UUID owner, String workflow, UUID subject, String status, Instant startedAt) {
        jdbc.sql("""
                        INSERT INTO workflow_runs (user_id, workflow, definition_version, subject_id, trigger, status,
                                                   current_step, started_at, updated_at, finished_at)
                        VALUES (:u, :w, 'workflows-v1', :s, 'UPLOAD', :st, 'USER_REVIEW', :t, :t,
                                CASE WHEN :st IN ('COMPLETED', 'FAILED') THEN CAST(:t AS timestamptz) END)""")
                .param("u", owner).param("w", workflow).param("s", subject).param("st", status)
                .param("t", startedAt.atOffset(ZoneOffset.UTC)).update();
    }

    /** The tool results the agent received in its last request. */
    private List<ChatStepRequest.ToolResult> lastResults(int expectedCalls) {
        ArgumentCaptor<ChatStepRequest> captor = ArgumentCaptor.forClass(ChatStepRequest.class);
        org.mockito.Mockito.verify(agent, org.mockito.Mockito.times(expectedCalls)).step(captor.capture());
        ChatStepRequest last = captor.getAllValues().get(expectedCalls - 1);
        return last.toolRounds().stream().flatMap(r -> r.results().stream()).toList();
    }

    // ---- the conversation is kept ----

    @Test
    void theLatestConversationIsShownAgainWithItsAnswersAndFallbacks() throws Exception {
        mvc.perform(get("/v1/chat/sessions/latest").with(TestUsers.as(user))).andExpect(status().isOk())
                .andExpect(jsonPath("$.sessionId").doesNotExist())
                .andExpect(jsonPath("$.messages").isEmpty());

        when(agent.step(any())).thenReturn(calls(new ChatStepRequest.ToolCall("c1", ChatTools.GET_SUBSCRIPTIONS, Map.of())),
                answer("You have no subscriptions yet."));
        String first = ask(user, "What do I pay?", null).andReturn().getResponse().getContentAsString();
        String session = JsonPath.read(first, "$.sessionId");
        when(agent.step(any())).thenThrow(new ChatUnavailableException("AI_HTTP_503"));
        ask(user, "And next month?", session).andExpect(jsonPath("$.fallback").value(true));

        mvc.perform(get("/v1/chat/sessions/latest").with(TestUsers.as(user))).andExpect(status().isOk())
                .andExpect(jsonPath("$.sessionId").value(session))
                .andExpect(jsonPath("$.retentionUntil").exists())
                .andExpect(jsonPath("$.messages.length()").value(4))
                .andExpect(jsonPath("$.messages[0].role").value("USER"))
                .andExpect(jsonPath("$.messages[0].text").value("What do I pay?"))
                .andExpect(jsonPath("$.messages[1].role").value("ASSISTANT"))
                .andExpect(jsonPath("$.messages[1].text").value("You have no subscriptions yet."))
                .andExpect(jsonPath("$.messages[1].toolsUsed[0]").value("get_subscriptions"))
                .andExpect(jsonPath("$.messages[1].fallback").value(false))
                .andExpect(jsonPath("$.messages[2].text").value("And next month?"))
                .andExpect(jsonPath("$.messages[3].fallback").value(true));
    }

    @Test
    void anotherUsersConversationAndAnExpiredOneAreNeverShown() throws Exception {
        UUID other = TestUsers.create(jdbc);
        when(agent.step(any())).thenReturn(answer("Hello other"));
        ask(other, "Hi from other", null).andExpect(status().isOk());
        mvc.perform(get("/v1/chat/sessions/latest").with(TestUsers.as(user)))
                .andExpect(jsonPath("$.messages").isEmpty());

        UUID expired = jdbc.sql("INSERT INTO chat_sessions (user_id, retention_until) VALUES (:u, :t) RETURNING id")
                .param("u", user).param("t", Instant.now().minus(Duration.ofMinutes(1)).atOffset(ZoneOffset.UTC))
                .query(UUID.class).single();
        jdbc.sql("INSERT INTO chat_messages (user_id, session_id, role, content) VALUES (:u, :s, 'USER', 'old')")
                .param("u", user).param("s", expired).update();
        mvc.perform(get("/v1/chat/sessions/latest").with(TestUsers.as(user)))
                .andExpect(jsonPath("$.messages").isEmpty());
    }

    @Test
    void newChatDeletesTheConversationAndOnlyTheOwnerCanDeleteIt() throws Exception {
        when(agent.step(any())).thenReturn(answer("Noted"));
        String session = JsonPath.read(ask(user, "Remember this", null).andReturn().getResponse().getContentAsString(),
                "$.sessionId");

        UUID other = TestUsers.create(jdbc);
        mvc.perform(delete("/v1/chat/sessions/" + session).with(TestUsers.as(other))).andExpect(status().isNotFound());
        mvc.perform(delete("/v1/chat/sessions/" + session).with(TestUsers.as(user))).andExpect(status().isNoContent());

        assertThat(jdbc.sql("SELECT count(*) FROM chat_messages WHERE user_id = :u").param("u", user)
                .query(Integer.class).single()).isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM agent_runs WHERE user_id = :u AND agent_role = 'CHATBOT'").param("u", user)
                .query(Integer.class).single()).isEqualTo(1); // the audit row stays; it holds no text
        mvc.perform(get("/v1/chat/sessions/latest").with(TestUsers.as(user))).andExpect(jsonPath("$.messages").isEmpty());
        mvc.perform(delete("/v1/chat/sessions/" + session).with(TestUsers.as(user))).andExpect(status().isNotFound());
        ask(user, "again", session).andExpect(status().isNotFound());
    }

    // ---- connected to the other agents ----

    @Test
    void theAssistantSeesTheUsersPendingDiscoveriesWithoutReceiptTextAndGetsAReviewButton() throws Exception {
        pendingDiscovery(user, evidence(user), "Deezer");
        UUID other = TestUsers.create(jdbc);
        pendingDiscovery(other, evidence(other), "OtherUsersService");
        when(agent.step(any())).thenReturn(
                calls(new ChatStepRequest.ToolCall("c1", ChatTools.GET_PENDING_DISCOVERIES, Map.of())),
                answer("Fortis found Deezer in a receipt. Please review it."));

        ask(user, "Did Fortis find anything new?", null).andExpect(status().isOk())
                .andExpect(jsonPath("$.actions.length()").value(1))
                .andExpect(jsonPath("$.actions[0].type").value("REVIEW_DISCOVERIES"))
                .andExpect(jsonPath("$.actions[0].count").value(1));

        String result = lastResults(2).get(0).content().toString();
        assertThat(result).contains("Deezer", "64.99").doesNotContain("OtherUsersService", "Synthetic receipt");
    }

    @Test
    void theAssistantSeesWhatTheAgentsDidForThisUserOnly() throws Exception {
        UUID receipt = evidence(user);
        pendingDiscovery(user, receipt, "Canva");
        run(user, "RECEIPT", receipt, "WAITING_FOR_USER", Instant.now().minus(Duration.ofHours(1)));
        run(user, "ANALYSIS", user, "COMPLETED", Instant.now().minus(Duration.ofHours(2)));
        UUID other = TestUsers.create(jdbc);
        run(other, "ANALYSIS", other, "FAILED", Instant.now());
        when(agent.step(any())).thenReturn(
                calls(new ChatStepRequest.ToolCall("c1", ChatTools.GET_AGENT_ACTIVITY, Map.of())),
                answer("Your Canva receipt is waiting for your review."));

        ask(user, "What have the agents done?", null).andExpect(status().isOk())
                .andExpect(jsonPath("$.actions").isEmpty());

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> runs = (List<Map<String, Object>>) lastResults(2).get(0).content().get("runs");
        assertThat(runs).hasSize(2);
        assertThat(runs.get(0)).containsEntry("workflow", "RECEIPT").containsEntry("status", "WAITING_FOR_USER")
                .containsEntry("about", "Canva");
        assertThat(runs.get(1)).containsEntry("workflow", "ANALYSIS").containsEntry("about", null);
    }

    @Test
    void aSubscriptionWithoutACurrentOfficialPriceGetsACheckButtonChosenByFixedRules() throws Exception {
        UUID sub = subscription("Synthflix");
        when(agent.step(any())).thenReturn(
                calls(new ChatStepRequest.ToolCall("c1", ChatTools.RESEARCH_PLAN_OPTIONS, Map.of("subscription_id", sub.toString()))),
                answer("Fortis has no verified official price for it yet."));

        String reply = ask(user, "Is my plan the official price?", null).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat((Object) JsonPath.read(reply, "$.actions[0].type")).isEqualTo("CHECK_OFFICIAL_PRICE");
        assertThat((Object) JsonPath.read(reply, "$.actions[0].subscriptionId")).isEqualTo(sub.toString());
        assertThat((String) JsonPath.read(reply, "$.actions[0].label")).startsWith("Synthflix");
        // Asking never starts a search: only the user's tap on the button does.
        assertThat(jdbc.sql("SELECT count(*) FROM research_lookups WHERE requested_by = :u").param("u", user)
                .query(Integer.class).single()).isZero();
    }

    @Test
    void noSubscriptionsGivesAnAddReceiptButtonAndAFallbackGivesNone() throws Exception {
        when(agent.step(any())).thenReturn(calls(new ChatStepRequest.ToolCall("c1", ChatTools.GET_SUBSCRIPTIONS, Map.of())),
                answer("You have no subscriptions in Fortis yet."));
        ask(user, "What do I have?", null).andExpect(jsonPath("$.actions[0].type").value("ADD_RECEIPT"));

        when(agent.step(any())).thenReturn(calls(new ChatStepRequest.ToolCall("c1", ChatTools.GET_SUBSCRIPTIONS, Map.of())))
                .thenThrow(new ChatUnavailableException("AI_HTTP_503"));
        ask(user, "What do I have?", null).andExpect(jsonPath("$.fallback").value(true))
                .andExpect(jsonPath("$.actions").isEmpty());
    }
}
