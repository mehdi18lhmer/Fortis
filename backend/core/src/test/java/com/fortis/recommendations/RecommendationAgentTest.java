package com.fortis.recommendations;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.web.client.ResourceAccessException;

import com.fortis.analysis.ValueAssessResponse;
import com.fortis.common.ai.AiServiceException;
import com.fortis.recommendations.RecommendationAgent.RunStatus;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The backend's half of the Recommendation Agent (ADR 0012), without Spring or a database:
 *   - the request is EXACTLY the shared contract fixture (docs/contracts/ai-api-v1, ADR 0014 §4);
 *   - every per-item check gives the template for that item only;
 *   - a failed call never throws, and gives the template for every item.
 */
class RecommendationAgentTest {

    private static final Path CONTRACTS = Path.of("../../docs/contracts/ai-api-v1/recommendations-generate");
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final LocalDate AS_OF = LocalDate.parse("2026-12-06");
    /** The analysis request id that gives the fixture's request_id "recommendation:analysis:…b101". */
    private static final String ANALYSIS_ID = "analysis:00000000-0000-4000-8000-00000000b101";

    private static final UUID SPOTIFY = UUID.fromString("00000000-0000-4000-8000-00000000c101");
    private static final UUID ADOBE = UUID.fromString("00000000-0000-4000-8000-00000000c102");
    private static final UUID SHAHID = UUID.fromString("00000000-0000-4000-8000-00000000c103");

    private final HttpRecommendationAgentClient client = mock(HttpRecommendationAgentClient.class);
    private final RecommendationAgent agent = new RecommendationAgent(client, true);

    // ---- the three subscriptions of request-analysis-v1.json, as AnalysisService builds them ---------------

    private static ValueAssessResponse.Assessment assessment(String subscription, String level, String quality,
            boolean provisional, List<String> reasons) {
        return new ValueAssessResponse.Assessment(subscription, level, quality, true, provisional, "value-v1-draft",
                "DRAFT", reasons, new ValueAssessResponse.Financial("COMPUTED", "MAD", "MONTHLY", "59.99"));
    }

    private static List<RecommendationAgent.Subject> fixtureSubjects() {
        return List.of(
                new RecommendationAgent.Subject(SPOTIFY, "Spotify", "Premium Individual", "CONFIRMED_BILLING",
                        new RecommendationGenerateRequest.Price("59.9900", "MAD", "MONTHLY"),
                        assessment(SPOTIFY.toString(), "HIGH", "PARTIAL", true,
                                List.of("POLICY_DRAFT", "USAGE_MISSING", "STRONG_DECLARED_VALUE")),
                        new RecommendationGenerateRequest.Questionnaire("00000000-0000-4000-8000-00000000d101", "q-v1",
                                5, 5, "COMFORTABLE", "HARD", "PERSONAL"),
                        new RecommendationGenerateRequest.Renewal(LocalDate.parse("2026-12-15"), "USER_PROVIDED")),
                new RecommendationAgent.Subject(ADOBE, "Adobe", "Creative Cloud", "CONFIRMED_BILLING",
                        new RecommendationGenerateRequest.Price("1200.0000", "MAD", "YEARLY"),
                        assessment(ADOBE.toString(), "LOW", "PARTIAL", true,
                                List.of("POLICY_DRAFT", "USAGE_MISSING", "LOW_DECLARED_VALUE", "BUDGET_STRAIN")),
                        new RecommendationGenerateRequest.Questionnaire("00000000-0000-4000-8000-00000000d102", "q-v1",
                                2, 1, "STRETCH", "EASY", "WORK"),
                        new RecommendationGenerateRequest.Renewal(LocalDate.parse("2027-01-10"), "STATED_ON_EVIDENCE")),
                new RecommendationAgent.Subject(SHAHID, "Shahid", null, "LIKELY",
                        new RecommendationGenerateRequest.Price("49.0000", "MAD", "MONTHLY"),
                        assessment(SHAHID.toString(), "INSUFFICIENT_EVIDENCE", "INSUFFICIENT", false,
                                List.of("POLICY_DRAFT", "QUESTIONNAIRE_MISSING", "USAGE_MISSING")),
                        null, null));
    }

    private static RecommendationGenerateResponse fixtureResponse() throws IOException {
        return JSON.readValue(Files.readString(CONTRACTS.resolve("response-analysis-v1.json")),
                RecommendationGenerateResponse.class);
    }

    private static RecommendationGenerateResponse.Item validated(UUID id, String action, String text) {
        return new RecommendationGenerateResponse.Item(id.toString(), "VALIDATED", action, text, List.of("COST"),
                List.of(action), List.of());
    }

    private static RecommendationGenerateResponse answer(String requestId, List<RecommendationGenerateResponse.Item> items) {
        return new RecommendationGenerateResponse("ai-api-v1", requestId, "recommendation-rules-v1", items,
                new RecommendationGenerateResponse.Agent("openai/gpt-oss-120b", "recommendation-prompt-v1",
                        "recommendation-agent-0.1.0", 812));
    }

    private RecommendationGenerateRequest sentRequest() {
        ArgumentCaptor<RecommendationGenerateRequest> sent = ArgumentCaptor.forClass(RecommendationGenerateRequest.class);
        verify(client).generate(sent.capture());
        return sent.getValue();
    }

    // ---- the contract -----------------------------------------------------------------------------------------

    @Test
    void theRequestIsExactlyTheSharedContractFixture() throws IOException {
        when(client.generate(any())).thenReturn(fixtureResponse());

        agent.propose(ANALYSIS_ID, AS_OF, fixtureSubjects());

        JsonNode sent = JSON.readTree(JSON.writeValueAsString(sentRequest()));
        JsonNode fixture = JSON.readTree(Files.readString(CONTRACTS.resolve("request-analysis-v1.json")));
        assertThat(sent).isEqualTo(fixture); // same fields, same values, nulls included: Python forbids extras
    }

    @Test
    void theFixtureAnswerGivesModelTextForValidatedItemsAndTheTemplateForTheRejectedOne() throws IOException {
        when(client.generate(any())).thenReturn(fixtureResponse());

        var proposals = agent.propose(ANALYSIS_ID, AS_OF, fixtureSubjects());

        assertThat(proposals.forSubscription(SPOTIFY).status()).isEqualTo(RunStatus.SUCCEEDED);
        assertThat(proposals.forSubscription(SPOTIFY).action()).isEqualTo("KEEP");
        assertThat(proposals.forSubscription(SPOTIFY).explanation()).startsWith("Spotify costs 59.99 MAD per month.");
        assertThat(proposals.forSubscription(ADOBE).action()).isEqualTo("REVIEW");
        assertThat(proposals.forSubscription(SHAHID).status()).isEqualTo(RunStatus.REJECTED_BY_VALIDATOR);
        assertThat(proposals.forSubscription(SHAHID).usable()).isFalse();
        assertThat(proposals.modelId()).isEqualTo("openai/gpt-oss-120b");
        assertThat(proposals.promptVersion()).isEqualTo("recommendation-prompt-v1");
        assertThat(proposals.agentVersion()).isEqualTo("recommendation-agent-0.1.0");
        assertThat(proposals.runRequestId(SPOTIFY))
                .isEqualTo("recommendation:analysis:00000000-0000-4000-8000-00000000b101:" + SPOTIFY);
    }

    // ---- when nothing is sent -------------------------------------------------------------------------------

    @Test
    void offByDefaultNothingIsSent() {
        var off = new RecommendationAgent(client, false);

        assertThat(off.propose(ANALYSIS_ID, AS_OF, fixtureSubjects())).isSameAs(RecommendationAgent.Proposals.NONE);
        verify(client, never()).generate(any());
    }

    @Test
    void moreThanTwentySubscriptionsKeepTheirTemplatesWithoutACall() {
        List<RecommendationAgent.Subject> many = new ArrayList<>();
        for (int i = 0; i < 21; i++) {
            UUID id = UUID.randomUUID();
            many.add(new RecommendationAgent.Subject(id, "Service " + i, null, "LIKELY",
                    new RecommendationGenerateRequest.Price("10.0000", "MAD", "MONTHLY"),
                    assessment(id.toString(), "HIGH", "PARTIAL", true, List.of()), null, null));
        }

        assertThat(agent.propose(ANALYSIS_ID, AS_OF, many)).isSameAs(RecommendationAgent.Proposals.NONE);
        verify(client, never()).generate(any());
    }

    @Test
    void anItemPythonWouldRefuseIsLeftOutAndTheRestIsNoLongerTheWholeSet() throws IOException {
        List<RecommendationAgent.Subject> subjects = new ArrayList<>(fixtureSubjects());
        UUID badPrice = UUID.randomUUID();
        subjects.add(new RecommendationAgent.Subject(badPrice, "Broken", null, "LIKELY",
                new RecommendationGenerateRequest.Price("12", "M4D", "MONTHLY"),
                new ValueAssessResponse.Assessment(badPrice.toString(), "INSUFFICIENT_EVIDENCE", "INSUFFICIENT", true,
                        false, "value-v1-draft", "DRAFT", List.of(), null), // financial null = unusable price
                null, null));
        UUID longName = UUID.randomUUID();
        subjects.add(new RecommendationAgent.Subject(longName, "x".repeat(201), null, "LIKELY",
                new RecommendationGenerateRequest.Price("12", "MAD", "MONTHLY"),
                assessment(longName.toString(), "HIGH", "PARTIAL", true, List.of()), null, null));
        when(client.generate(any())).thenReturn(fixtureResponse());

        var proposals = agent.propose(ANALYSIS_ID, AS_OF, subjects);

        RecommendationGenerateRequest sent = sentRequest();
        assertThat(sent.items()).extracting(RecommendationGenerateRequest.Item::subscriptionId)
                .containsExactly(SPOTIFY.toString(), ADOBE.toString(), SHAHID.toString());
        assertThat(sent.includesAllSubscriptions()).isFalse(); // a partial set: never a monthly total
        assertThat(proposals.forSubscription(badPrice)).isNull(); // not sent: template, no agent_runs row
        assertThat(proposals.forSubscription(longName)).isNull();
    }

    // ---- the per-item checks ---------------------------------------------------------------------------------

    @Test
    void anActionOutsideTheLevelsSetIsRefusedEvenIfPythonAcceptedIt() {
        when(client.generate(any())).thenAnswer(call -> answer(
                call.<RecommendationGenerateRequest>getArgument(0).requestId(), List.of(
                        validated(SPOTIFY, "REVIEW", "Spotify costs 59.99 MAD per month."), // HIGH allows KEEP only
                        validated(ADOBE, "KEEP", "Adobe Creative Cloud costs about 100.00 MAD per month."), // LOW: REVIEW
                        validated(SHAHID, "KEEP", "We don't know enough about Shahid yet to suggest a change."))));

        var proposals = agent.propose(ANALYSIS_ID, AS_OF, fixtureSubjects());

        assertThat(proposals.forSubscription(SPOTIFY).status()).isEqualTo(RunStatus.FALLBACK_USED);
        assertThat(proposals.forSubscription(ADOBE).status()).isEqualTo(RunStatus.FALLBACK_USED);
        assertThat(proposals.forSubscription(SHAHID).status()).isEqualTo(RunStatus.SUCCEEDED); // the others still count
    }

    @Test
    void missingDuplicatedAndUnknownItemsNeverReachTheDatabase() {
        UUID stranger = UUID.randomUUID();
        when(client.generate(any())).thenAnswer(call -> answer(
                call.<RecommendationGenerateRequest>getArgument(0).requestId(), List.of(
                        validated(ADOBE, "REVIEW", "First answer."),
                        validated(ADOBE, "REVIEW", "Second answer."),
                        validated(stranger, "KEEP", "About a subscription we did not send."),
                        validated(SHAHID, "KEEP", "We don't know enough about Shahid yet to suggest a change."))));

        var proposals = agent.propose(ANALYSIS_ID, AS_OF, fixtureSubjects());

        assertThat(proposals.forSubscription(SPOTIFY).status()).isEqualTo(RunStatus.FALLBACK_USED); // missing
        assertThat(proposals.forSubscription(ADOBE).status()).isEqualTo(RunStatus.FALLBACK_USED); // twice
        assertThat(proposals.forSubscription(stranger)).isNull(); // ignored
        assertThat(proposals.items()).hasSize(3);
    }

    @Test
    void textThatIsEmptyTooLongOrCarriesAnIdIsRefused() {
        List<RecommendationAgent.Subject> sent = fixtureSubjects();

        assertThat(RecommendationAgent.acceptableText("Spotify costs 59.99 MAD per month.", sent)).isTrue();
        assertThat(RecommendationAgent.acceptableText("", sent)).isFalse();
        assertThat(RecommendationAgent.acceptableText("a".repeat(401), sent)).isFalse();
        assertThat(RecommendationAgent.acceptableText("a".repeat(400), sent)).isTrue();
        assertThat(RecommendationAgent.acceptableText("See " + SPOTIFY + " for details.", sent)).isFalse();
        assertThat(RecommendationAgent.acceptableText("Ref 123e4567-e89b-42d3-a456-426614174000.", sent)).isFalse();
        assertThat(RecommendationAgent.acceptableText("Line one.\nLine two.", sent)).isFalse();
    }

    @Test
    void theExplanationIsStoredTrimmed() {
        when(client.generate(any())).thenAnswer(call -> answer(
                call.<RecommendationGenerateRequest>getArgument(0).requestId(),
                List.of(validated(SPOTIFY, "KEEP", "  Spotify costs 59.99 MAD per month.  "))));

        var proposals = agent.propose(ANALYSIS_ID, AS_OF, fixtureSubjects());

        assertThat(proposals.forSubscription(SPOTIFY).explanation()).isEqualTo("Spotify costs 59.99 MAD per month.");
    }

    // ---- a failed call: templates for all, never an exception ------------------------------------------------

    @Test
    void aFailedCallGivesTheTemplateForEveryItemAndNeverThrows() {
        when(client.generate(any())).thenThrow(new AiServiceException("AI_HTTP_503"));

        var proposals = agent.propose(ANALYSIS_ID, AS_OF, fixtureSubjects());

        assertThat(proposals.items().values()).hasSize(3)
                .allSatisfy(o -> assertThat(o.status()).isEqualTo(RunStatus.FAILED));
        assertThat(proposals.modelId()).isEqualTo("unreported");
        assertThat(proposals.latencyMs()).isNotNull().isNotNegative();
    }

    @Test
    void aReadTimeoutIsRecordedAsTimedOut() {
        var timeout = new ResourceAccessException("I/O error", new SocketTimeoutException("Read timed out"));
        when(client.generate(any())).thenThrow(new AiServiceException("AI_UNREACHABLE", timeout));

        var proposals = agent.propose(ANALYSIS_ID, AS_OF, fixtureSubjects());

        assertThat(proposals.items().values()).allSatisfy(o -> assertThat(o.status()).isEqualTo(RunStatus.TIMED_OUT));
    }

    @Test
    void evenAnUnexpectedBugInTheClientDoesNotFailTheAnalysis() {
        when(client.generate(any())).thenThrow(new IllegalStateException("bug"));

        var proposals = agent.propose(ANALYSIS_ID, AS_OF, fixtureSubjects());

        assertThat(proposals.items().values()).allSatisfy(o -> assertThat(o.status()).isEqualTo(RunStatus.FAILED));
    }
}
