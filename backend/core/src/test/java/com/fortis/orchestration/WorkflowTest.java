package com.fortis.orchestration;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import com.fortis.common.outbox.OutboxEvent;

/** The workflow definitions (unit test, no Spring). */
class WorkflowTest {

    @Test
    void theReceiptWorkflowWaitsForTheUserBetweenDiscoveryAndAnalysis() {
        assertThat(Workflow.RECEIPT.steps()).extracting(Workflow.Step::name)
                .containsExactly("DISCOVERY", "USER_REVIEW", "ANALYSIS");
        assertThat(Workflow.RECEIPT.gatePosition()).isEqualTo(1);
        assertThat(Workflow.RECEIPT.steps().get(0).jobType()).isEqualTo(OutboxEvent.EventTypes.EVIDENCE_RECEIVED);
        assertThat(Workflow.RECEIPT.steps().get(2).jobType()).isEqualTo(OutboxEvent.EventTypes.ANALYSIS_REQUESTED);
    }

    @Test
    void everyWorkflowStartsWithAJobAndNeverChainsTwoJobsWithoutAPerson() {
        for (Workflow w : Workflow.values()) {
            assertThat(w.steps().get(0).kind()).as(w.name()).isEqualTo(Workflow.Kind.JOB);
            for (int i = 1; i < w.steps().size(); i++) {
                if (w.steps().get(i).kind() == Workflow.Kind.JOB) {
                    assertThat(w.steps().get(i - 1).kind()).as(w + " step " + i).isEqualTo(Workflow.Kind.USER_GATE);
                }
            }
        }
        assertThat(Workflow.PRICE_CHECK.gatePosition()).isEqualTo(-1);
    }

    @Test
    void codesAreMadeSafeForTheDatabase() {
        assertThat(Orchestrator.code("ai_http_503")).isEqualTo("AI_HTTP_503");
        assertThat(Orchestrator.code("weird code: <x>")).isEqualTo("WEIRD_CODE___X_");
        assertThat(Orchestrator.code("A".repeat(80))).hasSize(60);
        assertThat(Orchestrator.code("  ")).isNull();
        assertThat(Orchestrator.code(null)).isNull();
    }
}
