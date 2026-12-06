package com.fortis.analysis;

import static com.fortis.analysis.AnalysisFixtures.RENEWAL;
import static com.fortis.analysis.AnalysisFixtures.response;
import static com.fortis.analysis.AnalysisFixtures.subscription;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import com.fortis.common.ai.AiServiceException;
import com.fortis.recommendations.HttpRecommendationAgentClient;
import com.fortis.recommendations.RecommendationGenerateRequest;
import com.fortis.recommendations.RecommendationGenerateResponse;
import com.fortis.support.IntegrationTest;
import com.fortis.support.TestUsers;

/**
 * The Recommendation Agent inside a real analysis run, on real PostgreSQL (ADR 0012), with the agent TURNED ON.
 * The Python endpoints are Mockito mocks; their JSON is covered by the client tests and the shared fixtures.
 *
 * What must hold: model text only for validated items, the template otherwise, one agent_runs row per item
 * sent (with the database's ownership links), the DRAFT gate unchanged, and the analysis never failing
 * because of the LLM.
 */
@IntegrationTest
@TestPropertySource(properties = "fortis.recommendation.agent.enabled=true")
class RecommendationAgentIntegrationTest {

    private static final ZoneId ZONE = ZoneId.of("Africa/Casablanca");
    private static final LocalDate AS_OF = LocalDate.parse("2026-12-18");
    private static final String MODEL_TEXT = "It costs 110.00 MAD per month and renews on 2026-12-21.";

    @MockitoBean
    private AnalysisClient client;

    @MockitoBean
    private ValueClient valueClient;

    @MockitoBean
    private HttpRecommendationAgentClient agentClient;

    @Autowired
    private AnalysisService analysis;

    @Autowired
    private JdbcClient jdbc;

    private UUID user;

    @BeforeEach
    void setUp() {
        user = TestUsers.create(jdbc);
        doAnswer(call -> response(call.getArgument(0), List.of(), List.of())).when(client).run(any());
        doAnswer(call -> AnalysisFixtures.valueResponse(call.getArgument(0), "HIGH")).when(valueClient).assess(any());
    }

    /** The agent answers each item it receives with {@code perItem}. */
    private void agentAnswers(Function<RecommendationGenerateRequest.Item, RecommendationGenerateResponse.Item> perItem) {
        doAnswer(call -> {
            RecommendationGenerateRequest request = call.getArgument(0);
            return new RecommendationGenerateResponse("ai-api-v1", request.requestId(), "recommendation-rules-v1",
                    request.items().stream().map(perItem).toList(),
                    new RecommendationGenerateResponse.Agent("openai/gpt-oss-120b", "recommendation-prompt-v1",
                            "recommendation-agent-0.1.0", 640));
        }).when(agentClient).generate(any());
    }

    private static RecommendationGenerateResponse.Item validated(RecommendationGenerateRequest.Item item) {
        return new RecommendationGenerateResponse.Item(item.subscriptionId(), "VALIDATED", "KEEP", MODEL_TEXT,
                List.of("COST", "RENEWAL"), List.of("KEEP"), List.of());
    }

    private static RecommendationGenerateResponse.Item rejected(RecommendationGenerateRequest.Item item) {
        return new RecommendationGenerateResponse.Item(item.subscriptionId(), "REJECTED", null, null, List.of(),
                List.of("KEEP"), List.of("UNGROUNDED_AMOUNT"));
    }

    private Map<String, Object> recommendation(UUID sub) {
        return jdbc.sql("""
                        SELECT r.action, r.status, r.explanation, r.model_version, r.prompt_version, r.agent_run_id,
                               r.assessment_id, r.reason_codes::text AS reasons
                          FROM recommendations r WHERE r.user_id = :u AND r.subscription_id = :s
                           AND r.status <> 'EXPIRED'""")
                .param("u", user).param("s", sub).query().singleRow();
    }

    private Map<String, Object> agentRun(UUID sub) {
        return jdbc.sql("""
                        SELECT id, request_id, status, model_id, prompt_version, agent_version, latency_ms,
                               analysis_run_id, assessment_id, input_ref
                          FROM agent_runs WHERE user_id = :u AND subscription_id = :s AND agent_role = 'RECOMMENDATION'""")
                .param("u", user).param("s", sub).query().singleRow();
    }

    @Test
    void aValidatedSuggestionIsStoredWithItsAuthorAndAnAuditRow() {
        UUID sub = subscription(jdbc, user, RENEWAL, "STATED_ON_EVIDENCE");
        agentAnswers(RecommendationAgentIntegrationTest::validated);

        var outcome = analysis.run(user, "analysis:agent-1", AS_OF, ZONE);

        assertThat(outcome.assessments()).isEqualTo(1);
        var run = agentRun(sub);
        assertThat(run).containsEntry("status", "SUCCEEDED").containsEntry("model_id", "openai/gpt-oss-120b")
                .containsEntry("prompt_version", "recommendation-prompt-v1")
                .containsEntry("agent_version", "recommendation-agent-0.1.0").containsEntry("latency_ms", 640)
                .containsEntry("request_id", "recommendation:analysis:agent-1:" + sub);
        var rec = recommendation(sub);
        assertThat(rec).containsEntry("action", "KEEP").containsEntry("explanation", MODEL_TEXT)
                .containsEntry("model_version", "openai/gpt-oss-120b")
                .containsEntry("prompt_version", "recommendation-prompt-v1")
                .containsEntry("agent_run_id", run.get("id"))
                .containsEntry("assessment_id", run.get("assessment_id"))
                .containsEntry("status", "DRAFT"); // the policy is a draft: the model can't make it visible
        assertThat((String) rec.get("reasons")).contains("RECOMMENDATION_AGENT").doesNotContain("DETERMINISTIC_TEMPLATE");
        UUID analysisRun = jdbc.sql("SELECT id FROM analysis_runs WHERE user_id = :u").param("u", user)
                .query(UUID.class).single();
        assertThat(run).containsEntry("analysis_run_id", analysisRun)
                .containsEntry("input_ref", "assessment:" + run.get("assessment_id"));
    }

    @Test
    void whatTheAgentGetsIsTheWholeSetWithNamesButNoUserIdOrNotes() {
        UUID sub = subscription(jdbc, user, RENEWAL, "STATED_ON_EVIDENCE");
        jdbc.sql("""
                        INSERT INTO questionnaire_responses (user_id, subscription_id, importance, satisfaction, notes,
                                                             questionnaire_version)
                        VALUES (:u, :s, 5, 4, 'private fixture note', 'questionnaire-v1')""")
                .param("u", user).param("s", sub).update();
        subscription(jdbc, TestUsers.create(jdbc), RENEWAL, "STATED_ON_EVIDENCE"); // someone else's
        agentAnswers(RecommendationAgentIntegrationTest::validated);

        analysis.run(user, "analysis:agent-2", AS_OF, ZONE);

        ArgumentCaptor<RecommendationGenerateRequest> sent = ArgumentCaptor.forClass(RecommendationGenerateRequest.class);
        verify(agentClient).generate(sent.capture());
        RecommendationGenerateRequest request = sent.getValue();
        assertThat(request.requestId()).isEqualTo("recommendation:analysis:agent-2");
        assertThat(request.asOf()).isEqualTo(AS_OF);
        assertThat(request.includesAllSubscriptions()).isTrue();
        assertThat(request.items()).hasSize(1); // only this user's subscription
        var item = request.items().getFirst();
        assertThat(item.subscriptionId()).isEqualTo(sub.toString());
        assertThat(item.merchant()).startsWith("Synthetic Merchant");
        assertThat(item.plan()).isEqualTo("Synthetic Pro");
        assertThat(item.price()).isEqualTo(new RecommendationGenerateRequest.Price("110.0000", "MAD", "MONTHLY"));
        assertThat(item.renewal()).isEqualTo(new RecommendationGenerateRequest.Renewal(RENEWAL, "STATED_ON_EVIDENCE"));
        assertThat(item.questionnaire().importance()).isEqualTo(5);
        assertThat(item.assessment().level()).isEqualTo("HIGH");
        assertThat(item.priceCheck()).isNull();
        assertThat(item.usage()).isNull();
        assertThat(request.toString()).doesNotContain(user.toString(), "private fixture note");
    }

    @Test
    void aRejectedSuggestionKeepsTheTemplateAndIsAudited() {
        UUID sub = subscription(jdbc, user, RENEWAL, "STATED_ON_EVIDENCE");
        agentAnswers(RecommendationAgentIntegrationTest::rejected);

        analysis.run(user, "analysis:agent-3", AS_OF, ZONE);

        assertThat(agentRun(sub)).containsEntry("status", "REJECTED_BY_VALIDATOR");
        var rec = recommendation(sub);
        assertThat(rec.get("model_version")).isNull();
        assertThat(rec.get("agent_run_id")).isNull();
        assertThat((String) rec.get("reasons")).contains("DETERMINISTIC_TEMPLATE");
    }

    @Test
    void whenTheAgentIsDownTheAnalysisStillSucceedsWithTemplates() {
        UUID first = subscription(jdbc, user, RENEWAL, "STATED_ON_EVIDENCE");
        UUID second = subscription(jdbc, user, RENEWAL, "USER_PROVIDED");
        doThrow(new AiServiceException("AI_HTTP_503")).when(agentClient).generate(any());

        var outcome = analysis.run(user, "analysis:agent-4", AS_OF, ZONE);

        assertThat(outcome.status()).isEqualTo("COMPLETED");
        assertThat(outcome.assessments()).isEqualTo(2);
        for (UUID sub : List.of(first, second)) {
            assertThat(agentRun(sub)).containsEntry("status", "FAILED").containsEntry("model_id", "unreported");
            assertThat(recommendation(sub).get("model_version")).isNull();
        }
    }

    @Test
    void aRepeatedRunAsksTheAgentOnceAndWritesOneAuditRowPerSubscription() {
        UUID sub = subscription(jdbc, user, RENEWAL, "STATED_ON_EVIDENCE");
        agentAnswers(RecommendationAgentIntegrationTest::validated);

        analysis.run(user, "analysis:agent-5", AS_OF, ZONE);
        var again = analysis.run(user, "analysis:agent-5", AS_OF, ZONE);

        assertThat(again.status()).isEqualTo("ALREADY_DONE");
        verify(agentClient, org.mockito.Mockito.times(1)).generate(any());
        assertThat(jdbc.sql("SELECT count(*) FROM agent_runs WHERE user_id = :u AND subscription_id = :s")
                .param("u", user).param("s", sub).query(Integer.class).single()).isEqualTo(1);
    }

    @Test
    void ifThePolicyIsDownTheAgentIsNeverAsked() {
        subscription(jdbc, user, RENEWAL, "STATED_ON_EVIDENCE");
        doThrow(new AiServiceException("AI_HTTP_503")).when(valueClient).assess(any());

        try {
            analysis.run(user, "analysis:agent-6", AS_OF, ZONE);
        } catch (AiServiceException expected) {
            // the analysis is retried later; nothing of this run is written
        }

        verify(agentClient, never()).generate(any());
        assertThat(jdbc.sql("SELECT count(*) FROM agent_runs WHERE user_id = :u").param("u", user)
                .query(Integer.class).single()).isZero();
    }
}
