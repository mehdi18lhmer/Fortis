package com.fortis.questionnaire;

import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fortis.common.outbox.Outbox;
import com.fortis.common.outbox.OutboxEvent;
import com.fortis.subscriptions.SubscriptionNotFoundException;
import com.fortis.subscriptions.SubscriptionRepository;

/**
 * STEP B — The user's answers about one subscription (ARCHITECTURE.md §9.1, §11.1).
 * New answers change the value assessment, so saving them also asks for a new analysis.
 */
@Service
public class QuestionnaireService {

    /** Version of the questions themselves; stored with every answer (§6 "versioned inputs"). */
    public static final String VERSION = "questionnaire-v1";

    private final QuestionnaireRepository questionnaires;
    private final SubscriptionRepository subscriptions;
    private final Outbox outbox;
    private final Clock clock;

    public QuestionnaireService(QuestionnaireRepository questionnaires, SubscriptionRepository subscriptions,
            Outbox outbox, Clock clock) {
        this.questionnaires = questionnaires;
        this.subscriptions = subscriptions;
        this.outbox = outbox;
        this.clock = clock;
    }

    /** The newest answers. @throws SubscriptionNotFoundException if it is not this user's subscription */
    public Optional<QuestionnaireRepository.Stored> latest(UUID userId, UUID subscriptionId) {
        if (!subscriptions.existsForUser(userId, subscriptionId)) {
            throw new SubscriptionNotFoundException();
        }
        return questionnaires.latest(userId, subscriptionId);
    }

    /**
     * TODO (you) — STEP B2: save the answers and ask for a new analysis, in ONE transaction.
     *
     * Plan:
     *   1. Ownership first: if (!subscriptions.existsForUser(userId, subscriptionId))
     *          throw new SubscriptionNotFoundException();      // 404, also for another user's id
     *      (The database foreign key would refuse it too, but with an ugly 500, not a clean 404.)
     *   2. Instant now = clock.instant();
     *      UUID responseId = questionnaires.insert(userId, subscriptionId, answers, VERSION, now);
     *   3. requestAnalysis(userId, responseId);                 // helper below, already done
     *   4. return questionnaires.latest(userId, subscriptionId).orElseThrow();
     *
     * Why one transaction? If the analysis request were saved without the answers (or the reverse),
     * the assessment would use stale answers or never run. @Transactional = both or neither.
     *
     * Test it with: ./mvnw test -Dtest=QuestionnaireIntegrationTest
     */
    @Transactional
    public QuestionnaireRepository.Stored save(UUID userId, UUID subscriptionId, QuestionnaireAnswers answers) {
        // 1. Ownership first: another user's subscription (or a made-up id) is a clean 404.
        if (!subscriptions.existsForUser(userId, subscriptionId)) {
            throw new SubscriptionNotFoundException();
        }

        // 2. Save the answers as a NEW row (older answers stay as history).
        Instant now = clock.instant();
        UUID responseId = questionnaires.insert(userId, subscriptionId, answers, VERSION, now);

        // 3. Ask for a new analysis, in the same transaction: both rows are saved, or neither.
        requestAnalysis(userId, responseId);

        // 4. Give back what is now stored (our insert is visible inside this transaction).
        return questionnaires.latest(userId, subscriptionId).orElseThrow();
    }

    /** Already done: one ANALYSIS_REQUESTED per saved response (its id is in the key). */
    void requestAnalysis(UUID userId, UUID responseId) {
        outbox.add(new OutboxEvent.New(
                "analysis:questionnaire:" + responseId,
                OutboxEvent.EventTypes.ANALYSIS_REQUESTED,
                userId,
                Map.of("userId", userId.toString(), "reason", "QUESTIONNAIRE_ANSWERED")));
    }
}
