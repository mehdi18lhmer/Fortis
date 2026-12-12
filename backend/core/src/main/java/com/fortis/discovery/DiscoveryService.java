package com.fortis.discovery;

import java.util.Optional;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.fortis.consent.ConsentGate;
import com.fortis.common.outbox.JdbcOutbox;
import com.fortis.common.outbox.OutboxEvent;
import com.fortis.ingestion.EvidenceRepository;
import com.fortis.ingestion.ReceiptService;
import com.fortis.ingestion.ReceiptStatus;

/**
 * STEP 3 — Turns one saved receipt into a discovery candidate (ARCHITECTURE.md §8.1, §18 step 4).
 *
 *   evidence text --HTTP--> Python Discovery Agent --> proposal
 *                 --ExtractionValidator--> checked fields
 *                 --one transaction--> agent_runs row + discovery_candidates row + evidence status
 *
 * Note WHERE the transaction is. The slow HTTP call to Python happens OUTSIDE any database
 * transaction (holding a transaction open for seconds while an LLM thinks would block other work).
 * Only the three quick writes at the end run in one transaction, via TransactionTemplate:
 * "run this block in a transaction; commit if it returns, roll back if it throws".
 */
@Service
public class DiscoveryService {

    private final DiscoveryClient client;
    private final ExtractionValidator validator;
    private final EvidenceRepository evidence;
    private final DiscoveryCandidateRepository candidates;
    private final AgentRunRepository agentRuns;
    private final TransactionTemplate transaction;
    private final ConsentGate consents;
    private final JdbcOutbox outbox;

    public DiscoveryService(DiscoveryClient client, ExtractionValidator validator, EvidenceRepository evidence,
            DiscoveryCandidateRepository candidates, AgentRunRepository agentRuns, TransactionTemplate transaction,
            ConsentGate consents, JdbcOutbox outbox) {
        this.client = client;
        this.validator = validator;
        this.evidence = evidence;
        this.candidates = candidates;
        this.agentRuns = agentRuns;
        this.transaction = transaction;
        this.consents = consents;
        this.outbox = outbox;
    }

    /** What happened to one receipt (handy for logs and tests). */
    public enum Outcome {
        /** A candidate was created (status EXTRACTED or NEEDS_REVIEW). */
        CANDIDATE_CREATED,
        /** The agent said this is not a subscription receipt; evidence marked INVALID. */
        ABSTAINED,
        /** Already processed earlier (a retried event): nothing to do. */
        ALREADY_DONE,
        /** The receipt text no longer exists (deleted/redacted): nothing to read. */
        NO_TEXT,
        /** The lease expired or another worker already reclaimed this event. */
        CLAIM_LOST,
        /**
         * The user revoked the consent after sending the receipt: the text is NOT sent to the AI
         * and the receipt is marked INVALID ("could not be processed"). §8.1 "revoked consent =>
         * stop intake".
         */
        CONSENT_MISSING
    }

    /**
     * @throws DiscoveryUnavailableException when Python could not answer; the worker retries later
     */
    /** evidence.source_type of a receipt read from a connected mailbox (Gmail). */
    static final String EMAIL_SOURCE = "EMAIL_RECEIPT";
    static final String FORWARDED_EMAIL_SOURCE = "EMAIL_FORWARDING";

    public Outcome process(UUID userId, UUID evidenceId) {
        return process(userId, evidenceId, null);
    }

    /** Processes a claimed receipt and commits its result only while completing that same claim. */
    public Outcome process(UUID userId, UUID evidenceId, OutboxEvent claim) {
        // Idempotent: the outbox may deliver the same event twice (e.g. after a crash).
        if (candidates.existsForEvidence(userId, evidenceId)) {
            return completeWithoutWrites(claim, Outcome.ALREADY_DONE);
        }
        Optional<String> text = evidence.findText(userId, evidenceId);
        if (text.isEmpty()) {
            return completeWithoutWrites(claim, Outcome.NO_TEXT);
        }
        // Consent again, right before the text leaves for the AI: the user may have revoked it
        // since the receipt was saved. Each source has its own consent: an email from Gmail needs
        // EMAIL_RECEIPT + DISCOVERY, a pasted receipt DOCUMENT_UPLOAD + DISCOVERY.
        String sourceType = evidence.findSourceType(userId, evidenceId).orElse(null);
        boolean forwardedEmail = FORWARDED_EMAIL_SOURCE.equals(sourceType);
        boolean fromEmail = EMAIL_SOURCE.equals(sourceType) || forwardedEmail;
        String consentSource = fromEmail ? EMAIL_SOURCE : ReceiptService.CONSENT_SOURCE;
        String provider = forwardedEmail ? ReceiptService.FORWARDING_PROVIDER
                : fromEmail ? evidence.findConnectionProvider(userId, evidenceId).orElse(null) : null;
        boolean consentActive = provider == null
                ? consents.isActive(userId, consentSource, ReceiptService.CONSENT_PURPOSE)
                : consents.isActiveForProvider(userId, consentSource, ReceiptService.CONSENT_PURPOSE, provider);
        if (!consentActive) {
            boolean committed = completeClaim(claim, () -> {
                evidence.markStatus(userId, evidenceId, ReceiptStatus.INVALID, null);
                evidence.markMessageOutcome(userId, evidenceId, "FAILED");
            });
            return committed ? Outcome.CONSENT_MISSING : Outcome.CLAIM_LOST;
        }

        String requestId = UUID.randomUUID().toString();
        ExtractionResponse response = client.extract(new ExtractionRequest(ExtractionRequest.SCHEMA_VERSION, requestId,
                fromEmail ? EMAIL_SOURCE : "PASTED_TEXT", text.get()));

        if (ExtractionResponse.ABSTAINED.equals(response.status())) {
            boolean committed = completeClaim(claim, () -> {
                agentRuns.insertDiscoveryRun(userId, requestId, response.agent(), "ABSTAINED",
                        safeReason(response.abstentionReason()), evidenceId);
                evidence.markStatus(userId, evidenceId, ReceiptStatus.INVALID, version(response));
                evidence.markMessageOutcome(userId, evidenceId, "NOT_BILLING");
            });
            return committed ? Outcome.ABSTAINED : Outcome.CLAIM_LOST;
        }
        if (!ExtractionResponse.COMPLETED.equals(response.status())) {
            throw new DiscoveryUnavailableException("AI_UNKNOWN_STATUS");
        }

        ExtractionValidator.ValidatedExtraction checked = validator.validate(response.fields(), text.get());
        // A merchant-less proposal is still stored (the user can name it in step 4), but the
        // receipt is flagged NEEDS_REVIEW instead of EXTRACTED.
        ReceiptStatus newStatus = checked.quality() == ExtractionValidator.Quality.AMBIGUOUS
                ? ReceiptStatus.NEEDS_REVIEW
                : ReceiptStatus.EXTRACTED;

        boolean committed = completeClaim(claim, () -> {
            UUID runId = agentRuns.insertDiscoveryRun(userId, requestId, response.agent(), "SUCCEEDED", null, evidenceId);
            candidates.insert(userId, evidenceId, checked, version(response),
                    response.agent() == null ? null : response.agent().modelId(), runId);
            evidence.markStatus(userId, evidenceId, newStatus, version(response));
            evidence.markMessageOutcome(userId, evidenceId, "CANDIDATE_CREATED");
        });
        return committed ? Outcome.CANDIDATE_CREATED : Outcome.CLAIM_LOST;
    }

    private Outcome completeWithoutWrites(OutboxEvent claim, Outcome outcome) {
        return claim == null || outbox.markProcessed(claim) ? outcome : Outcome.CLAIM_LOST;
    }

    private boolean completeClaim(OutboxEvent claim, Runnable writes) {
        Boolean committed = transaction.execute(tx -> {
            if (claim != null && !outbox.markProcessed(claim)) {
                return false;
            }
            writes.run();
            return true;
        });
        return Boolean.TRUE.equals(committed);
    }

    private static String version(ExtractionResponse response) {
        return response.agent() == null || response.agent().agentVersion() == null
                ? "unreported"
                : response.agent().agentVersion();
    }

    /** The reason is stored in the database: keep it a short code, never free text from the LLM. */
    private static String safeReason(String reason) {
        return reason != null && reason.matches("^[A-Z_]{1,64}$") ? reason : "UNSPECIFIED";
    }
}
