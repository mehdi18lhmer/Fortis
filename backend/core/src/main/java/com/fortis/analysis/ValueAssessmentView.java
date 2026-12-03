package com.fortis.analysis;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * STEP C — The JSON of GET /v1/subscriptions/{id}/value-assessment (ARCHITECTURE.md §11.1: "value
 * level, evidence quality, reasons, policy version").
 *
 * THE DRAFT GATE: a level from a policy version the team has not approved is WITHHELD — the app
 * gets level = null and withheldReason = POLICY_NOT_APPROVED. It still learns that an assessment
 * exists, which version made it, and whether usage was missing, so it can say "assessment pending
 * review" instead of showing an unapproved label (§9.4).
 *
 * @param level           HIGH / MODERATE / LOW / INSUFFICIENT_EVIDENCE, or null when withheld or not assessed
 * @param evidenceQuality COMPLETE / PARTIAL / INSUFFICIENT, or null when withheld or not assessed
 * @param provisional     true = a label made from partial evidence (only when shown)
 * @param reasons         the policy's reason codes (only when shown; empty otherwise)
 * @param withheldReason  null when shown; POLICY_NOT_APPROVED or NOT_ASSESSED_YET otherwise
 */
public record ValueAssessmentView(
        UUID subscriptionId,
        String level,
        String evidenceQuality,
        boolean usageMissing,
        boolean provisional,
        String policyVersion,
        boolean policyApproved,
        List<String> reasons,
        Instant assessedAt,
        String withheldReason) {

    public static final String POLICY_NOT_APPROVED = "POLICY_NOT_APPROVED";
    public static final String NOT_ASSESSED_YET = "NOT_ASSESSED_YET";

    /** No assessment exists yet for this subscription (already done). */
    public static ValueAssessmentView notAssessed(UUID subscriptionId) {
        return new ValueAssessmentView(subscriptionId, null, null, true, false, null, false, List.of(), null,
                NOT_ASSESSED_YET);
    }

    /**
     * TODO (you) — STEP C1: the draft gate.
     *
     * Plan:
     *   1. boolean approved = approvedVersions.contains(row.policyVersion());
     *   2. If NOT approved, return a view that HIDES the label:
     *        level = null, evidenceQuality = null, provisional = false, reasons = List.of(),
     *        withheldReason = POLICY_NOT_APPROVED
     *      but still shows: subscriptionId, usageMissing, policyVersion, policyApproved = false, assessedAt.
     *   3. If approved, show everything:
     *        provisional = !"INSUFFICIENT_EVIDENCE".equals(row.level()) && "PARTIAL".equals(row.evidenceQuality())
     *        (the same rule as the Python policy's `provisional` property)
     *        withheldReason = null, policyApproved = true, reasons = row.reasons().
     *
     * Why hide the reasons too? Codes like STRONG_DECLARED_VALUE or LOW_DECLARED_VALUE are the label
     * in other words. Showing them would show the unapproved label anyway.
     *
     * Test it with: ./mvnw test -Dtest=ValueAssessmentViewTest
     */
    public static ValueAssessmentView from(ValueAssessmentRepository.Latest row, Set<String> approvedVersions) {
        // 1. Only a version the team approved may show its label (null version = never approved).
        boolean approved = row.policyVersion() != null && approvedVersions.contains(row.policyVersion());

        // 2. Not approved: say an assessment exists, but hide the label AND the reasons (they reveal it).
        if (!approved) {
            return new ValueAssessmentView(row.subscriptionId(), null, null, row.usageMissing(), false,
                    row.policyVersion(), false, List.of(), row.assessedAt(), POLICY_NOT_APPROVED);
        }

        // 3. Approved: show everything. Same "provisional" rule as the Python policy.
        boolean provisional = !"INSUFFICIENT_EVIDENCE".equals(row.level())
                && "PARTIAL".equals(row.evidenceQuality());
        List<String> reasons = row.reasons() == null ? List.of() : List.copyOf(row.reasons());
        return new ValueAssessmentView(row.subscriptionId(), row.level(), row.evidenceQuality(), row.usageMissing(),
                provisional, row.policyVersion(), true, reasons, row.assessedAt(), null);
    }
}
