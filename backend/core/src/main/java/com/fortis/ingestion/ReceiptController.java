package com.fortis.ingestion;

import jakarta.validation.Valid;

import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import com.fortis.common.security.CurrentUser;

/**
 * Receipt intake: the front door where receipts enter Fortis (ARCHITECTURE.md §11.1, §18 step 3).
 *
 * Step 1: receives JSON.
 * Step 2: input is validated (@Valid); invalid input gets 400 Bad Request.
 * Step 3: the work is done by ReceiptService; this class only speaks HTTP.
 * Step 5: 201 Created for a new receipt, 200 OK for a retry, 409 Conflict for a reused key.
 * GET /v1/evidence/receipts/{id}: the receipt's status, so the app can wait until the Discovery
 *         worker has read it (RECEIVED -> EXTRACTED / NEEDS_REVIEW / INVALID). 404 if not this user's.
 * NEW:    only a logged-in user gets here (SecurityConfig answers 401 otherwise), and the owner
 *         of the receipt comes from CurrentUser — the request body has no user field at all.
 */
@RestController // this class answers HTTP requests
public class ReceiptController {
    // Jackson is the library inside Spring that converts JSON <-> Java objects.
    // You don't call it yourself; Spring does.

    private final ReceiptService service;
    private final CurrentUser currentUser;

    // Constructor injection: Spring passes in the beans.
    public ReceiptController(ReceiptService service, CurrentUser currentUser) {
        this.service = service;
        this.currentUser = currentUser;
    }

    @PostMapping("/v1/evidence/receipts")
    // Jackson: JSON -> ReceiptRequest   (because of @RequestBody)
    // @Valid: check the rules written on ReceiptRequest first; if one fails, Spring answers 400
    // and this method never runs.
    //
    // ResponseEntity = the body PLUS the HTTP status code. We need it because the status changes:
    // a plain "return response" would always be 200.
    public ResponseEntity<ReceiptResponse> receive(@Valid @RequestBody ReceiptRequest request) {
        ReceiptService.IntakeResult result = service.receive(currentUser.id(), request);
        HttpStatus status = result.created() ? HttpStatus.CREATED : HttpStatus.OK; // 201 or 200
        return ResponseEntity.status(status).body(ReceiptResponse.from(result.receipt()));
        // A reused key with different text never reaches this line: the service throws
        // IdempotencyKeyConflictException and ApiExceptionHandler answers 409.
    }

    @GetMapping("/v1/evidence/receipts/{id}")
    public ReceiptResponse status(@PathVariable UUID id) {
        return service.find(currentUser.id(), id)
                .map(ReceiptResponse::from)
                .orElseThrow(ReceiptNotFoundException::new);
    }
}
