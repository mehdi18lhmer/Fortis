package com.fortis.recommendations;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.fortis.analysis.PolicyApprovals;
import com.fortis.analysis.ValueAssessResponse;

/**
 * STEP B — Stores the suggestion for a new assessment (inside the analysis transaction).
 *
 * WHO WRITES THE TEXT (ADR 0012): the Recommendation Agent's text when RecommendationAgent accepted it for
 * this subscription; otherwise today's deterministic template (agent off, call failed, item rejected or a
 * backend check failed). Each subscription the agent was asked about also gets one agent_runs row, with
 * the outcome, whichever text is stored.
 *
 * DRAFT POLICY GATE: while the value policy is a draft ("value-v1-draft", policyStatus DRAFT), its
 * labels are "not approved for user-facing labels" (ai/service/README.md, ARCHITECTURE.md §9.4). So
 * the recommendation is stored with status DRAFT, which the app will not show (GET /v1/recommendations
 * only lists PRESENTED). It becomes PRESENTED only when BOTH say so: the Python policy reports
 * policyStatus APPROVED, AND the team listed that version in fortis.value.approved-policy-versions
 * (PolicyApprovals). No code change is needed for that switch. The SAME gate applies to model text and
 * templates: the model can never make a suggestion visible.
 */
@Service
public class RecommendationService {

    public static final String DRAFT = "DRAFT";
    public static final String PRESENTED = "PRESENTED";
    /** Added to the policy's reasons when the agent wrote the text (templates add DETERMINISTIC_TEMPLATE). */
    public static final String AGENT_REASON = "RECOMMENDATION_AGENT";

    private final RecommendationRepository recommendations;
    private final RecommendationTemplates templates;
    private final PolicyApprovals approvals;
    private final RecommendationAgentRunRepository agentRuns;

    public RecommendationService(RecommendationRepository recommendations, RecommendationTemplates templates,
            PolicyApprovals approvals, RecommendationAgentRunRepository agentRuns) {
        this.recommendations = recommendations;
        this.templates = templates;
        this.approvals = approvals;
        this.agentRuns = agentRuns;
    }

    /**
     * @param analysisRunId the analysis_runs row the assessment belongs to
     * @param proposals     what the Recommendation Agent answered for this run ({@link RecommendationAgent.Proposals#NONE}
     *                      when it was not asked)
     * @return the new recommendation id
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public UUID recordForAssessment(UUID userId, UUID subscriptionId, UUID assessmentId, UUID analysisRunId,
            ValueAssessResponse.Assessment assessment, List<UUID> evidenceIds,
            RecommendationAgent.Proposals proposals, Instant now) {
        String status = approvals.isApproved(assessment.policyVersion(), assessment.policyStatus()) ? PRESENTED : DRAFT;
        recommendations.expireOpen(userId, subscriptionId, now);

        RecommendationAgent.ItemOutcome outcome = proposals.forSubscription(subscriptionId);
        UUID agentRunId = outcome == null ? null
                : agentRuns.insert(userId, proposals, subscriptionId, analysisRunId, assessmentId, outcome.status(), now);

        if (outcome != null && outcome.usable()) {
            List<String> reasons = new ArrayList<>(assessment.reasons());
            reasons.add(AGENT_REASON);
            RecommendationDraft draft = new RecommendationDraft(outcome.action(), outcome.explanation(), reasons);
            return recommendations.insertFromAgent(userId, subscriptionId, assessmentId, draft, evidenceIds,
                    assessment.policyVersion(), status, proposals.modelId(), proposals.promptVersion(), agentRunId, now);
        }
        RecommendationDraft draft = templates.draft(assessment);
        return recommendations.insertTemplate(userId, subscriptionId, assessmentId, draft, evidenceIds,
                assessment.policyVersion(), status, now);
    }
}
