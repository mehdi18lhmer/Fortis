package com.fortis.ingestion;

import java.time.Clock;
import java.util.Map;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fortis.common.outbox.Outbox;
import com.fortis.common.outbox.OutboxEvent;
import com.fortis.consent.ConsentGate;
import com.fortis.orchestration.Workflow;
import com.fortis.orchestration.Workflows;

/**
 * STEP 3 + STEP 5 — The business rules for receiving a receipt.
 *
 * The 3 layers and their jobs:
 *   Controller  = HTTP only: read the request, call the service, choose the status code.
 *   Service     = the RULES (this class): what is a new receipt, what is a retry, what is a conflict.
 *   Repository  = storage only: save and find.
 * Because the rules live here and nowhere else, the same rules apply if receipts later also
 * arrive by email forwarding or a Gmail sync, not only through this HTTP endpoint.
 *
 * @Service marks this as a business-logic bean; Spring creates one instance.
 */
@Service
public class ReceiptService {

    /**
     * The consent a pasted receipt needs (ARCHITECTURE.md §19.1, §4 "user-provided receipt documents"):
     * the user gives Fortis a receipt themselves (DOCUMENT_UPLOAD) so Fortis can find subscriptions in
     * it (DISCOVERY). The Discovery worker checks the same consent again before the text goes to the AI.
     */
    public static final String CONSENT_SOURCE = "DOCUMENT_UPLOAD";
    public static final String CONSENT_PURPOSE = "DISCOVERY";
    public static final String FORWARDING_SOURCE = "EMAIL_RECEIPT";
    public static final String FORWARDING_PROVIDER = "FORWARDING";

    private final ReceiptRepository repository;
    private final Workflows workflows;
    private final Clock clock;
    private final ConsentGate consents;

    /**
     * CONSTRUCTOR INJECTION: Spring sees this constructor and passes in the beans it needs
     * (the repository, the outbox and the Clock from ClockConfig). We never write "new" for them.
     * The fields are final, so they can never change after the service is built.
     */
    /** Without the orchestrator's record (unit tests): the job still goes to the outbox. */
    public ReceiptService(ReceiptRepository repository, Outbox outbox, Clock clock, ConsentGate consents) {
        this(repository, Workflows.untracked(outbox), clock, consents);
    }

    @Autowired
    public ReceiptService(ReceiptRepository repository, Workflows workflows, Clock clock, ConsentGate consents) {
        this.repository = repository;
        this.workflows = workflows;
        this.clock = clock;
        this.consents = consents;
    }

    /**
     * The result of receiving a receipt.
     *
     * @param receipt the stored receipt (new, or the one saved earlier with the same key)
     * @param created true = this call created it (HTTP 201); false = it was a retry (HTTP 200)
     */
    public record IntakeResult(Receipt receipt, boolean created) {
    }

    /**
     * STEP 5 — IDEMPOTENCY: receiving the same receipt twice must not create two receipts.
     *
     * Phones lose network and retry. Without this, one receipt could become two subscriptions
     * and two reminders (ARCHITECTURE.md §19: duplicate event => single record).
     *
     *   1st time with a key          -> save it + outbox event, created = true -> 201 Created
     *   same key + same text again   -> return the FIRST receipt               -> 200 OK (same receiptId)
     *   same key + different text    -> IdempotencyKeyConflictException        -> 409 Conflict
     *
     * The key is unique PER USER (done: the Day 20 TODO). Two users may pick the same key.
     * "Same text" is checked with the SHA-256 fingerprint, not by reading the old text back.
     *
     * @Transactional: the receipt AND its outbox event are saved in ONE transaction. If anything
     * fails (an exception), PostgreSQL rolls BOTH back — no receipt that the worker never sees,
     * and no worker event for a receipt that was not saved.
     *
     * CONSENT FIRST (§19.1): without an active DOCUMENT_UPLOAD + DISCOVERY consent nothing is saved
     * and ConsentRequiredException answers 403. The check locks the consent row until this
     * transaction ends, so a revoke at the same moment waits: the receipt is either saved while the
     * consent is active, or not at all. A retry of an earlier receipt is checked too: after a revoke,
     * no intake at all.
     *
     * @param userId the logged-in user (from CurrentUser in the controller — never from the request)
     */
    @Transactional
    public IntakeResult receive(UUID userId, ReceiptRequest request) {
        consents.requireActive(userId, CONSENT_SOURCE, CONSENT_PURPOSE);
        return intake(userId, request.idempotencyKey(), request.text(), "PASTED_TEXT", "app_paste", "UPLOAD");
    }

    /** Receives plain-text content normalized by the trusted inbound-mail adapter. */
    @Transactional
    public IntakeResult receiveForwarded(UUID userId, String messageId, String text) {
        consents.requireActiveForProvider(userId, FORWARDING_SOURCE, CONSENT_PURPOSE, FORWARDING_PROVIDER);
        if (messageId == null || messageId.isBlank() || messageId.length() > 200
                || text == null || text.isBlank() || text.length() > ReceiptRequest.TEXT_MAX_LENGTH) {
            throw new InvalidForwardedReceiptException();
        }
        return intake(userId, "forwarded-" + com.fortis.common.Sha256.hex(messageId), text,
                "EMAIL_FORWARDING", "forwarding", "FORWARDING");
    }

    private IntakeResult intake(UUID userId, String idempotencyKey, String text, String sourceType,
            String channel, String trigger) {
        Receipt candidate = Receipt.newReceipt(userId, idempotencyKey, text, clock.instant());

        // One atomic call: either our candidate is saved, or we get the receipt that already
        // had this (user, key). Two parallel requests can never both be "created".
        Receipt stored = repository.saveIfAbsent(candidate, text, sourceType, channel);

        if (stored.id().equals(candidate.id())) {
            // A new receipt: open a RECEIPT workflow, whose first job asks the Discovery worker to
            // extract it (ARCHITECTURE.md §3.6, §8.1).
            workflows.start(Workflow.RECEIPT, userId, stored.id(), trigger, new OutboxEvent.New(
                    "evidence-received:" + stored.id(), // stable key: adding it twice is harmless
                    OutboxEvent.EventTypes.EVIDENCE_RECEIVED,
                    stored.id(),
                    // Only ids in the payload — never the receipt text (personal data).
                    Map.of("evidenceId", stored.id().toString(), "userId", userId.toString()), userId));
            return new IntakeResult(stored, true);
        }
        if (stored.contentSha256().equals(candidate.contentSha256())) {
            return new IntakeResult(stored, false); // a retry of the same receipt
        }
        throw new IdempotencyKeyConflictException(); // same key, different receipt
    }

    /**
     * One of THIS user's receipts, e.g. to see if the Discovery worker has read it yet
     * (status RECEIVED -> EXTRACTED / NEEDS_REVIEW / INVALID). Another user's id finds nothing.
     */
    public java.util.Optional<Receipt> find(UUID userId, UUID receiptId) {
        return repository.findById(userId, receiptId);
    }
}
