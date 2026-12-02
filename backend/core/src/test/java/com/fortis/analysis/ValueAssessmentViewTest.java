package com.fortis.analysis;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.fortis.common.Money;

/**
 * STEP C — Unit tests for your TODO in ValueAssessmentView.from() (the draft gate), plus the small
 * helpers PolicyApprovals and Money.
 * Run only this class: ./mvnw test -Dtest=ValueAssessmentViewTest
 */
class ValueAssessmentViewTest {

    private static final UUID SUB = UUID.fromString("30000000-0000-4000-8000-0000000000c1");
    private static final Instant AT = Instant.parse("2026-12-02T10:00:00Z");

    private static ValueAssessmentRepository.Latest row(String level, String quality, String version) {
        return new ValueAssessmentRepository.Latest(SUB, level, quality, true, version,
                List.of("POLICY_DRAFT", "STRONG_DECLARED_VALUE"), AT);
    }

    // ---- from(): your TODO -------------------------------------------------------------------

    @Test
    void anUnapprovedPolicysLabelIsWithheldReasonsToo() {
        var view = ValueAssessmentView.from(row("HIGH", "PARTIAL", "value-v1-draft"), Set.of());

        assertThat(view.level()).isNull();
        assertThat(view.evidenceQuality()).isNull();
        assertThat(view.reasons()).isEmpty(); // "STRONG_DECLARED_VALUE" would reveal the label
        assertThat(view.provisional()).isFalse();
        assertThat(view.policyApproved()).isFalse();
        assertThat(view.withheldReason()).isEqualTo("POLICY_NOT_APPROVED");
        // still visible: that an assessment exists, by which version, when, and without usage
        assertThat(view.policyVersion()).isEqualTo("value-v1-draft");
        assertThat(view.assessedAt()).isEqualTo(AT);
        assertThat(view.usageMissing()).isTrue();
        assertThat(view.subscriptionId()).isEqualTo(SUB);
    }

    @Test
    void anApprovedPolicysLabelIsShown() {
        var view = ValueAssessmentView.from(row("HIGH", "PARTIAL", "value-v1"), Set.of("value-v1"));

        assertThat(view.level()).isEqualTo("HIGH");
        assertThat(view.evidenceQuality()).isEqualTo("PARTIAL");
        assertThat(view.provisional()).isTrue();
        assertThat(view.policyApproved()).isTrue();
        assertThat(view.reasons()).containsExactly("POLICY_DRAFT", "STRONG_DECLARED_VALUE");
        assertThat(view.withheldReason()).isNull();
    }

    @Test
    void approvingAnotherVersionDoesNotApproveThisOne() {
        var view = ValueAssessmentView.from(row("HIGH", "PARTIAL", "value-v1-draft"), Set.of("value-v1"));
        assertThat(view.level()).isNull();
    }

    @Test
    void insufficientEvidenceIsNeverProvisional() {
        var view = ValueAssessmentView.from(row("INSUFFICIENT_EVIDENCE", "INSUFFICIENT", "value-v1"), Set.of("value-v1"));
        assertThat(view.level()).isEqualTo("INSUFFICIENT_EVIDENCE");
        assertThat(view.provisional()).isFalse();
    }

    @Test
    void aCompleteLabelIsNotProvisional() {
        var view = ValueAssessmentView.from(row("MODERATE", "COMPLETE", "value-v1"), Set.of("value-v1"));
        assertThat(view.provisional()).isFalse();
    }

    // ---- already done --------------------------------------------------------------------------

    @Test
    void notAssessedYetSaysSo() {
        var view = ValueAssessmentView.notAssessed(SUB);
        assertThat(view.level()).isNull();
        assertThat(view.withheldReason()).isEqualTo("NOT_ASSESSED_YET");
    }

    @Test
    void policyApprovalsNeedTheVersionListedAndForFreshResultsAlsoTheApprovedStatus() {
        var approvals = new PolicyApprovals(List.of("value-v1", " "));
        assertThat(approvals.isApproved("value-v1")).isTrue();
        assertThat(approvals.isApproved("value-v1-draft")).isFalse();
        assertThat(approvals.isApproved(null)).isFalse();
        assertThat(approvals.isApproved("value-v1", "APPROVED")).isTrue();
        assertThat(approvals.isApproved("value-v1", "DRAFT")).isFalse(); // the policy itself says draft
        assertThat(new PolicyApprovals(List.of()).isApproved("value-v1", "APPROVED")).isFalse();
    }

    @Test
    void moneyKeepsTwoDecimalsAndRealDigitsAndUnknownStaysNull() {
        assertThat(Money.display(new java.math.BigDecimal("59.9900"))).isEqualTo("59.99");
        assertThat(Money.display(new java.math.BigDecimal("110.0000"))).isEqualTo("110.00");
        assertThat(Money.display(new java.math.BigDecimal("9.9999"))).isEqualTo("9.9999");
        assertThat(Money.display(new java.math.BigDecimal("1200"))).isEqualTo("1200.00");
        assertThat(Money.display(java.math.BigDecimal.ZERO)).isEqualTo("0.00"); // a real, known zero
        assertThat(Money.display(null)).isNull();
    }
}
