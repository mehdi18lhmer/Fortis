package com.fortis.questionnaire;

import java.time.Instant;
import java.util.UUID;

import jakarta.validation.Valid;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import com.fortis.common.security.CurrentUser;

/**
 * STEP B — ARCHITECTURE.md §11.1:
 *   GET /v1/subscriptions/{id}/questionnaire  -> the newest answers (all null if never answered)
 *   PUT /v1/subscriptions/{id}/questionnaire  -> save new answers (a new row; history is kept)
 *
 * PUT, not POST: the client sends the full set of answers it wants as "current". Sending the same
 * answers twice leaves the current answers the same (a new history row is still written).
 */
@RestController
public class QuestionnaireController {

    private final QuestionnaireService questionnaires;
    private final CurrentUser currentUser;

    public QuestionnaireController(QuestionnaireService questionnaires, CurrentUser currentUser) {
        this.questionnaires = questionnaires;
        this.currentUser = currentUser;
    }

    /** @param answeredAt null when never answered */
    public record QuestionnaireView(UUID subscriptionId, String questionnaireVersion, QuestionnaireAnswers answers,
            Instant answeredAt) {

        static QuestionnaireView of(QuestionnaireRepository.Stored s) {
            return new QuestionnaireView(s.subscriptionId(), s.questionnaireVersion(), s.answers(), s.createdAt());
        }
    }

    @GetMapping("/v1/subscriptions/{id}/questionnaire")
    public QuestionnaireView get(@PathVariable UUID id) {
        return questionnaires.latest(currentUser.id(), id)
                .map(QuestionnaireView::of)
                .orElse(new QuestionnaireView(id, QuestionnaireService.VERSION,
                        new QuestionnaireAnswers(null, null, null, null, null, null), null));
    }

    @PutMapping("/v1/subscriptions/{id}/questionnaire")
    public QuestionnaireView put(@PathVariable UUID id, @Valid @RequestBody QuestionnaireAnswers answers) {
        return QuestionnaireView.of(questionnaires.save(currentUser.id(), id, answers));
    }
}
