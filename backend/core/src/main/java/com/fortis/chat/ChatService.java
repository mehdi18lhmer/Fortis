package com.fortis.chat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * POST /v1/chat/messages (ARCHITECTURE.md §3.5, §8.5): one question in, one answer out.
 *
 * 1. Save the question (new or existing session of THIS user). Short transaction.
 * 2. Ask the Chatbot Agent, step by step, OUTSIDE any transaction (an AI call takes seconds and must
 *    not hold database locks). When it asks for tools, run them here for this user only and ask again.
 *    Bounded: at most {@link #MAX_TOOL_ROUNDS} tool rounds and {@code fortis.chat.total-timeout}.
 * 3. Save the answer and its agent_runs audit row. Short transaction.
 *
 * If the agent is down, too slow, loops, or its answer fails the checks, the user gets a fixed,
 * readable fallback (`fallback: true`) instead of an error: the question is still saved and audited.
 */
@Service
public class ChatService {

    static final int MAX_TOOL_ROUNDS = 3;
    static final int HISTORY_TURNS = 20;
    /** How many past questions and answers the app shows when the chat opens again. */
    static final int SHOWN_MESSAGES = 100;
    static final String FALLBACK_ANSWER = "Sorry, I can't answer that right now. Your subscriptions and renewals"
            + " are still up to date on the Subscriptions screen.";

    private static final Logger log = LoggerFactory.getLogger(ChatService.class);

    private final ChatRepository chats;
    private final ChatClient agent;
    private final ChatTools tools;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final Duration retention;
    private final Duration totalTimeout;
    private final int maxQuestionsPerHour;

    public ChatService(ChatRepository chats, ChatClient agent, ChatTools tools, TransactionTemplate tx, Clock clock,
            @Value("${fortis.chat.retention:P30D}") Duration retention,
            @Value("${fortis.chat.total-timeout:PT45S}") Duration totalTimeout,
            @Value("${fortis.chat.max-questions-per-hour:30}") int maxQuestionsPerHour) {
        this.chats = chats;
        this.agent = agent;
        this.tools = tools;
        this.tx = tx;
        this.clock = clock;
        this.retention = retention;
        this.totalTimeout = totalTimeout;
        this.maxQuestionsPerHour = maxQuestionsPerHour;
    }

    private record Question(UUID sessionId, UUID messageId, List<ChatRepository.Turn> history) {
    }

    /** What the agent loop produced. @param runStatus the agent_runs status */
    private record Outcome(String answer, boolean fallback, String runStatus, List<String> toolsUsed,
            ChatStepResponse.Agent agent, List<ChatAction> actions) {
    }

    /**
     * @throws ChatSessionNotFoundException if sessionId is not this user's or has expired
     * @throws ChatRateLimitedException     if the user asked too many questions in the last hour
     */
    public ChatReply ask(UUID userId, ChatRequest request) {
        String text = request.message().strip();
        Question question = tx.execute(status -> save(userId, request.sessionId(), text));

        long started = System.nanoTime();
        String requestId = "chat:" + question.messageId();
        Outcome outcome = converse(userId, requestId, question.history(), started);
        int latencyMs = (int) Math.min(Integer.MAX_VALUE, (System.nanoTime() - started) / 1_000_000);

        return tx.execute(status -> {
            Instant now = clock.instant();
            UUID runId = chats.insertRun(userId, requestId, outcome.agent(), outcome.runStatus(), outcome.toolsUsed(),
                    latencyMs, question.messageId());
            ChatRepository.Stored answer = chats.insertMessage(userId, question.sessionId(), "ASSISTANT",
                    outcome.answer(), outcome.toolsUsed(), runId, now);
            chats.touchSession(userId, question.sessionId(), now, now.plus(retention));
            return new ChatReply(question.sessionId(), answer.id(), outcome.answer(), outcome.toolsUsed(),
                    outcome.fallback(), answer.createdAt(), outcome.actions());
        });
    }

    /** The user's latest conversation that has not expired, to show again (ADR 0009); NONE if there is none. */
    public ChatHistory latest(UUID userId) {
        return chats.latestSession(userId, clock.instant())
                .map(session -> new ChatHistory(session.id(), session.retentionUntil(),
                        chats.shownMessages(userId, session.id(), SHOWN_MESSAGES).stream()
                                .map(m -> new ChatHistory.Message(m.id(), m.role(), m.content(), m.toolNames(),
                                        m.fallback(), m.createdAt()))
                                .toList()))
                .orElse(ChatHistory.NONE);
    }

    /**
     * Deletes one of the user's conversations now ("New chat"). The agent_runs audit rows stay: they hold no text.
     *
     * @throws ChatSessionNotFoundException if it is not this user's (or already deleted)
     */
    public void delete(UUID userId, UUID sessionId) {
        if (!tx.execute(status -> chats.deleteSession(userId, sessionId))) {
            throw new ChatSessionNotFoundException();
        }
    }

    private Question save(UUID userId, UUID sessionId, String text) {
        Instant now = clock.instant();
        if (chats.questionsSince(userId, now.minus(Duration.ofHours(1))) >= maxQuestionsPerHour) {
            throw new ChatRateLimitedException();
        }
        UUID session = sessionId;
        if (session == null) {
            session = chats.createSession(userId, now, now.plus(retention));
        } else if (!chats.lockSession(userId, session, now)) {
            throw new ChatSessionNotFoundException();
        }
        UUID messageId = chats.insertMessage(userId, session, "USER", text, List.of(), null, now).id();
        return new Question(session, messageId, chats.recentTurns(userId, session, HISTORY_TURNS));
    }

    private Outcome converse(UUID userId, String requestId, List<ChatRepository.Turn> history, long started) {
        List<ChatStepRequest.Message> messages = history.stream()
                .map(t -> new ChatStepRequest.Message(t.role().toLowerCase(java.util.Locale.ROOT), t.content()))
                .toList();
        List<ChatStepRequest.ToolRound> rounds = new ArrayList<>();
        List<String> used = new ArrayList<>();
        List<ChatStepRequest.ToolResult> allResults = new ArrayList<>();
        ChatStepResponse.Agent lastAgent = null;

        for (int step = 0; step <= MAX_TOOL_ROUNDS; step++) {
            if (Duration.ofNanos(System.nanoTime() - started).compareTo(totalTimeout) > 0) {
                return fallback("TIMED_OUT", "TIMED_OUT", used, lastAgent);
            }
            ChatStepResponse response;
            try {
                response = agent.step(new ChatStepRequest(ChatStepRequest.SCHEMA_VERSION, requestId, messages,
                        List.copyOf(rounds), ChatTools.NAMES));
            } catch (ChatUnavailableException e) {
                return fallback("FALLBACK_USED", e.code(), used, lastAgent);
            }
            lastAgent = response.agent();

            switch (response.status()) {
                case ChatStepResponse.ANSWER -> {
                    if (response.answer() == null || response.answer().isBlank()) {
                        return fallback("FALLBACK_USED", "AI_EMPTY_ANSWER", used, lastAgent);
                    }
                    return new Outcome(response.answer().strip(), false, "SUCCEEDED", List.copyOf(used), lastAgent,
                            ChatAction.from(allResults));
                }
                case ChatStepResponse.TOOL_CALLS -> {
                    List<ChatStepRequest.ToolCall> calls = response.toolCalls() == null ? List.of() : response.toolCalls();
                    if (calls.isEmpty() || step == MAX_TOOL_ROUNDS) {
                        return fallback("FALLBACK_USED", calls.isEmpty() ? "AI_NO_TOOL_CALLS" : "TOO_MANY_STEPS",
                                used, lastAgent);
                    }
                    List<ChatStepRequest.ToolResult> results = new ArrayList<>();
                    for (ChatStepRequest.ToolCall call : calls) {
                        // Defense in depth: the AI service already checks the allowlist; check it again here.
                        Map<String, Object> result = ChatTools.NAMES.contains(call.name())
                                ? tools.run(userId, call.name(), call.arguments())
                                : Map.of("error", "UNKNOWN_TOOL");
                        results.add(new ChatStepRequest.ToolResult(call.id(), call.name(), result));
                        used.add(call.name());
                    }
                    rounds.add(new ChatStepRequest.ToolRound(calls, results));
                    allResults.addAll(results);
                }
                case ChatStepResponse.REJECTED -> {
                    return fallback("REJECTED_BY_VALIDATOR", "REJECTED_" + response.rejectionReason(), used, lastAgent);
                }
                default -> {
                    return fallback("FALLBACK_USED", "AI_BAD_RESPONSE", used, lastAgent);
                }
            }
        }
        return fallback("FALLBACK_USED", "TOO_MANY_STEPS", used, lastAgent); // not reached
    }

    private Outcome fallback(String runStatus, String code, List<String> used, ChatStepResponse.Agent agent) {
        // A code only: never the question, the answer or a tool result (§13).
        log.warn("chat fallback: {}", code);
        return new Outcome(FALLBACK_ANSWER, true, runStatus, List.copyOf(used), agent, List.of());
    }
}
