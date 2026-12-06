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

    @Transactional
    public QuestionnaireRepository.Stored save(UUID userId, UUID subscriptionId, QuestionnaireAnswers answers) {
        if (!subscriptions.existsForUser(userId, subscriptionId)) {
            throw new SubscriptionNotFoundException();
        }
        Instant now = clock.instant();
        UUID responseId = questionnaires.insert(userId, subscriptionId, answers, VERSION, now);
        requestAnalysis(userId, responseId);
        return new QuestionnaireRepository.Stored(responseId, subscriptionId, VERSION, answers, now);
    }

    /** Already done: one ANALYSIS_REQUESTED per saved response (its id is in the key). */
    void requestAnalysis(UUID userId, UUID responseId) {
        outbox.add(new OutboxEvent.New(
                "analysis:questionnaire:" + responseId,
                OutboxEvent.EventTypes.ANALYSIS_REQUESTED,
                userId,
                Map.of("userId", userId.toString(), "reason", "QUESTIONNAIRE_ANSWERED"), userId));
    }
}
