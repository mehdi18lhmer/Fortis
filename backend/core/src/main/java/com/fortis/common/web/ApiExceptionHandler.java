package com.fortis.common.web;

import java.net.URI;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

import com.fortis.chat.ChatRateLimitedException;
import com.fortis.chat.ChatSessionNotFoundException;
import com.fortis.consent.ConsentNotFoundException;
import com.fortis.consent.ConsentPolicyOutdatedException;
import com.fortis.consent.ConsentRequiredException;
import com.fortis.consent.InvalidConsentScopeException;
import com.fortis.discovery.DiscoveryAlreadyReviewedException;
import com.fortis.discovery.DiscoveryNotFoundException;
import com.fortis.ingestion.IdempotencyKeyConflictException;
import com.fortis.ingestion.ReceiptNotFoundException;
import com.fortis.recommendations.RecommendationNotFoundException;
import com.fortis.subscriptions.SubscriptionFields;
import com.fortis.subscriptions.SubscriptionNotFoundException;

/**
 * STEP 6 — One place that turns errors into clear JSON for the whole API (ARCHITECTURE.md §11.3).
 *
 * @RestControllerAdvice = "apply this to every controller". When any controller throws an
 * exception, Spring looks here for a matching @ExceptionHandler and sends its answer.
 * So controllers stay clean: they never build error responses themselves.
 *
 * Every error uses the standard "problem details" JSON (RFC 9457), for example:
 *   {
 *     "type": "https://fortis.app/problems/validation",
 *     "title": "Invalid request",
 *     "status": 400,
 *     "detail": "One or more fields are invalid.",
 *     "instance": "/v1/evidence/receipts",
 *     "errors": [ {"field": "text", "message": "text is required"} ]
 *   }
 * The mobile app reads "status" and "type" to know what happened, and "errors" to show the user
 * which field to fix.
 *
 * Extending ResponseEntityExceptionHandler gives us Spring's standard handling for the common
 * web errors (broken JSON -> 400, wrong content type -> 415, ...) and lets us customise some.
 */
@RestControllerAdvice
public class ApiExceptionHandler extends ResponseEntityExceptionHandler {

    /** "type" values: stable ids the app can rely on. They don't need to be real web pages. */
    static final URI VALIDATION_TYPE = URI.create("https://fortis.app/problems/validation");
    static final URI IDEMPOTENCY_CONFLICT_TYPE = URI.create("https://fortis.app/problems/idempotency-key-conflict");
    static final URI NOT_FOUND_TYPE = URI.create("https://fortis.app/problems/not-found");
    static final URI GMAIL_UNAVAILABLE_TYPE = URI.create("https://fortis.app/problems/gmail-unavailable");
    static final URI VOICE_UNAVAILABLE_TYPE = URI.create("https://fortis.app/problems/voice-unavailable");
    static final URI ALREADY_REVIEWED_TYPE = URI.create("https://fortis.app/problems/already-reviewed");
    static final URI CONSENT_POLICY_OUTDATED_TYPE = URI.create("https://fortis.app/problems/consent-policy-outdated");
    static final URI RATE_LIMITED_TYPE = URI.create("https://fortis.app/problems/rate-limited");
    static final URI CONSENT_REQUIRED_TYPE = URI.create("https://fortis.app/problems/consent-required");

    /**
     * 400 — the input broke a rule from ReceiptRequest (@NotBlank, @Size, @Pattern).
     * Spring throws MethodArgumentNotValidException when @Valid fails; we add the list of fields.
     *
     * Security: we return the field name and OUR message, never the rejected value. The value is
     * the user's input (maybe a whole receipt with personal data) and must not be echoed or logged.
     */
    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(
            MethodArgumentNotValidException ex, HttpHeaders headers, HttpStatusCode status, WebRequest request) {

        List<Map<String, String>> errors = ex.getBindingResult().getFieldErrors().stream()
                .map(error -> Map.of(
                        "field", error.getField(),
                        "message", String.valueOf(error.getDefaultMessage())))
                // Sorted, so the same bad request always gives the same answer (easy to test).
                .sorted(Comparator.comparing((Map<String, String> e) -> e.get("field"))
                        .thenComparing(e -> e.get("message")))
                .toList();

        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, "One or more fields are invalid.");
        problem.setType(VALIDATION_TYPE);
        problem.setTitle("Invalid request");
        problem.setProperty("errors", errors); // extra fields are allowed in problem details

        return handleExceptionInternal(ex, problem, headers, status, request);
    }

    /** 409 — the idempotency key was already used for a different receipt (see ReceiptService). */
    @ExceptionHandler(IdempotencyKeyConflictException.class)
    ProblemDetail handleIdempotencyConflict(IdempotencyKeyConflictException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.getMessage());
        problem.setType(IDEMPOTENCY_CONFLICT_TYPE);
        problem.setTitle("Idempotency key conflict");
        return problem;
    }

    /** 404 — no such discovery / subscription / receipt / consent / chat session / recommendation for this user. */
    @ExceptionHandler({DiscoveryNotFoundException.class, SubscriptionNotFoundException.class,
            ReceiptNotFoundException.class, ConsentNotFoundException.class, ChatSessionNotFoundException.class,
            RecommendationNotFoundException.class,
            com.fortis.connections.ConnectionExceptions.ConnectionNotFound.class,
            com.fortis.orchestration.WorkflowNotFoundException.class})
    ProblemDetail handleNotFound(RuntimeException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, ex.getMessage());
        problem.setType(NOT_FOUND_TYPE);
        problem.setTitle("Not found");
        return problem;
    }

    /** 429 — too many chat questions, price checks or voice calls in the last hour (each costs AI calls). */
    @ExceptionHandler({ChatRateLimitedException.class, com.fortis.research.PriceCheckRateLimitedException.class,
            com.fortis.research.NewsCheckRateLimitedException.class,
            com.fortis.voice.VoiceExceptions.VoiceRateLimited.class})
    ProblemDetail handleRateLimited(RuntimeException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.TOO_MANY_REQUESTS, ex.getMessage());
        problem.setType(RATE_LIMITED_TYPE);
        problem.setTitle("Too many requests");
        return problem;
    }

    /** 409 — the discovery was already confirmed, corrected or rejected. */
    @ExceptionHandler(DiscoveryAlreadyReviewedException.class)
    ProblemDetail handleAlreadyReviewed(DiscoveryAlreadyReviewedException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.getMessage());
        problem.setType(ALREADY_REVIEWED_TYPE);
        problem.setTitle("Already reviewed");
        return problem;
    }

    /**
     * 400 — the final subscription fields (proposal + corrections) are not usable, e.g. no
     * merchant. Same "validation" type and "errors" list as a @Valid failure, so the app handles
     * both the same way.
     */
    @ExceptionHandler(SubscriptionFields.InvalidFieldsException.class)
    ProblemDetail handleInvalidFields(SubscriptionFields.InvalidFieldsException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "One or more fields are invalid.");
        problem.setType(VALIDATION_TYPE);
        problem.setTitle("Invalid request");
        problem.setProperty("errors", ex.problems().stream()
                .map(p -> Map.of("field", p.field(), "message", p.message()))
                .toList());
        return problem;
    }

    /**
     * 409 — the user agreed to an older consent text. "currentPolicyVersion" tells the app which
     * text to show before asking again.
     */
    @ExceptionHandler(ConsentPolicyOutdatedException.class)
    ProblemDetail handleConsentPolicyOutdated(ConsentPolicyOutdatedException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.getMessage());
        problem.setType(CONSENT_POLICY_OUTDATED_TYPE);
        problem.setTitle("Consent text changed");
        problem.setProperty("currentPolicyVersion", ex.currentPolicyVersion());
        return problem;
    }

    /** 400 — the consent scope is too large. Same "validation" shape as a @Valid failure. */
    @ExceptionHandler(InvalidConsentScopeException.class)
    ProblemDetail handleInvalidConsentScope(InvalidConsentScopeException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "One or more fields are invalid.");
        problem.setType(VALIDATION_TYPE);
        problem.setTitle("Invalid request");
        problem.setProperty("errors", List.of(Map.of("field", "scope", "message", ex.getMessage())));
        return problem;
    }

    /**
     * 403 — the user has not allowed this data use, so nothing was collected (§19.1). The app asks
     * the user for exactly this consent (sourceType + purpose, showing the policyVersion text), sends
     * POST /v1/consents, then retries.
     */
    /** 503 — the Gmail connection is switched off or not configured on this server. */
    @ExceptionHandler(com.fortis.connections.ConnectionExceptions.GmailUnavailable.class)
    ProblemDetail handleGmailUnavailable(RuntimeException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, ex.getMessage());
        problem.setType(GMAIL_UNAVAILABLE_TYPE);
        problem.setTitle("Gmail not available");
        return problem;
    }

    /** 503 — voice calls with Fori are switched off or not configured on this server (ADR 0010). */
    @ExceptionHandler(com.fortis.voice.VoiceExceptions.VoiceUnavailable.class)
    ProblemDetail handleVoiceUnavailable(RuntimeException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, ex.getMessage());
        problem.setType(VOICE_UNAVAILABLE_TYPE);
        problem.setTitle("Voice not available");
        return problem;
    }

    @ExceptionHandler(com.fortis.connections.ConnectionExceptions.OutlookUnavailable.class)
    ProblemDetail handleOutlookUnavailable(RuntimeException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, ex.getMessage());
        problem.setType(URI.create("https://fortis.app/problems/outlook-unavailable"));
        problem.setTitle("Outlook not available");
        return problem;
    }

    /** 400 — the app asked to come back to a link that is not its own. */
    @ExceptionHandler(com.fortis.connections.ConnectionExceptions.InvalidReturnUri.class)
    ProblemDetail handleInvalidReturnUri(RuntimeException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, ex.getMessage());
        problem.setType(VALIDATION_TYPE);
        problem.setTitle("Invalid request");
        return problem;
    }

    @ExceptionHandler(ConsentRequiredException.class)
    ProblemDetail handleConsentRequired(ConsentRequiredException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.FORBIDDEN, ex.getMessage());
        problem.setType(CONSENT_REQUIRED_TYPE);
        problem.setTitle("Consent required");
        problem.setProperty("sourceType", ex.sourceType());
        problem.setProperty("purpose", ex.purpose());
        problem.setProperty("policyVersion", ex.policyVersion());
        return problem;
    }
}
