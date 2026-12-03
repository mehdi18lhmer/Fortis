package com.fortis.analysis;

import java.util.List;
import java.util.Set;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * STEP C — The ONE place that says which value-policy versions the team has APPROVED for users
 * (ARCHITECTURE.md §9.4: "The rubric … must be approved by the team before it is shown to users").
 *
 * Configured in application.properties: fortis.value.approved-policy-versions (empty today, because
 * "value-v1-draft" is a draft). Approving a version is a reviewed config change, not a code change,
 * and it is visible in git history.
 *
 * Used by:
 *   - RecommendationService: a recommendation is PRESENTED only for an approved policy, else DRAFT;
 *   - GET /v1/subscriptions/{id}/value-assessment: the level is withheld unless approved.
 */
@Component
public class PolicyApprovals {

    private final Set<String> approvedVersions;

    public PolicyApprovals(@Value("${fortis.value.approved-policy-versions:}") List<String> approvedVersions) {
        this.approvedVersions = Set.copyOf(approvedVersions.stream().filter(v -> !v.isBlank()).toList());
    }

    /** True only if the team approved this exact version. */
    public boolean isApproved(String policyVersion) {
        return policyVersion != null && approvedVersions.contains(policyVersion);
    }

    /** For a fresh Python result: the policy must ALSO call itself approved (a draft never shows). */
    public boolean isApproved(String policyVersion, String policyStatus) {
        return "APPROVED".equals(policyStatus) && isApproved(policyVersion);
    }

    public Set<String> approvedVersions() {
        return approvedVersions;
    }
}
