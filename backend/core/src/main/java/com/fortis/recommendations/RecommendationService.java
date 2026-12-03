package com.fortis.recommendations;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.fortis.analysis.PolicyApprovals;
import com.fortis.analysis.ValueAssessResponse;

/**
 * STEP B — Stores the template suggestion for a new assessment (inside the analysis transaction).
 *
 * DRAFT POLICY GATE: while the value policy is a draft ("value-v1-draft", policyStatus DRAFT), its
 * labels are "not approved for user-facing labels" (ai/service/README.md, ARCHITECTURE.md §9.4). So
 * the recommendation is stored with status DRAFT, which the app will not show (GET /v1/recommendations
 * only lists PRESENTED). It becomes PRESENTED only when BOTH say so: the Python policy reports
 * policyStatus APPROVED, AND the team listed that version in fortis.value.approved-policy-versions
 * (PolicyApprovals). No code change is needed for that switch.
 */
@Service
public class RecommendationService {

    public static final String DRAFT = "DRAFT";
    public static final String PRESENTED = "PRESENTED";

    private final RecommendationRepository recommendations;
    private final RecommendationTemplates templates;
    private final PolicyApprovals approvals;

    public RecommendationService(RecommendationRepository recommendations, RecommendationTemplates templates,
            PolicyApprovals approvals) {
        this.recommendations = recommendations;
        this.templates = templates;
        this.approvals = approvals;
    }

    /** @return the new recommendation id */
    @Transactional(propagation = Propagation.MANDATORY)
    public UUID recordForAssessment(UUID userId, UUID subscriptionId, UUID assessmentId,
            ValueAssessResponse.Assessment assessment, List<UUID> evidenceIds, Instant now) {
        RecommendationDraft draft = templates.draft(assessment);
        String status = approvals.isApproved(assessment.policyVersion(), assessment.policyStatus()) ? PRESENTED : DRAFT;
        recommendations.expireOpen(userId, subscriptionId, now);
        return recommendations.insertTemplate(userId, subscriptionId, assessmentId, draft, evidenceIds,
                assessment.policyVersion(), status, now);
    }
}
