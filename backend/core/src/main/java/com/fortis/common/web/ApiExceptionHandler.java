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

import com.fortis.ingestion.IdempotencyKeyConflictException;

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
}
