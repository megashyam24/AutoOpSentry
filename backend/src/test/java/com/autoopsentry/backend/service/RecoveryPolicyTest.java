package com.autoopsentry.backend.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import com.autoopsentry.backend.TestProperties;
import com.autoopsentry.backend.model.AiAnalysis;
import com.autoopsentry.backend.model.AnalysisSource;
import com.autoopsentry.backend.model.FailureCategory;
import com.autoopsentry.backend.model.RecoveryAction;
import com.autoopsentry.backend.model.RecoveryDecision;
import com.autoopsentry.backend.model.Severity;

class RecoveryPolicyTest {

    private final RecoveryPolicy policy = new RecoveryPolicy(TestProperties.defaults());

    @Test
    void retriesConfidentTransientFailure() {
        RecoveryDecision decision = policy.decide(analysis(Severity.MEDIUM, FailureCategory.TIMEOUT, true, 0.9), 0);

        assertThat(decision.action()).isEqualTo(RecoveryAction.RETRY);
        assertThat(decision.reason()).contains("retry 1 of 3");
    }

    @Test
    void neverRetriesNonTransientCategoryEvenIfAiSaysRecoverable() {
        RecoveryDecision decision = policy.decide(analysis(Severity.LOW, FailureCategory.AUTHENTICATION, true, 0.99), 0);

        assertThat(decision.action()).isEqualTo(RecoveryAction.ESCALATE);
    }

    @Test
    void escalatesCriticalSeverity() {
        RecoveryDecision decision = policy.decide(analysis(Severity.CRITICAL, FailureCategory.TIMEOUT, true, 0.99), 0);

        assertThat(decision.action()).isEqualTo(RecoveryAction.ESCALATE);
    }

    @Test
    void escalatesWhenAnalysisSaysNotRecoverable() {
        RecoveryDecision decision = policy.decide(analysis(Severity.MEDIUM, FailureCategory.NETWORK, false, 0.9), 0);

        assertThat(decision.action()).isEqualTo(RecoveryAction.ESCALATE);
    }

    @Test
    void escalatesLowConfidence() {
        RecoveryDecision decision = policy.decide(analysis(Severity.MEDIUM, FailureCategory.TIMEOUT, true, 0.5), 0);

        assertThat(decision.action()).isEqualTo(RecoveryAction.ESCALATE);
        assertThat(decision.reason()).contains("0.50").contains("0.70");
    }

    @Test
    void escalatesOnceRetryBudgetIsUsedUp() {
        AiAnalysis transientFailure = analysis(Severity.MEDIUM, FailureCategory.RATE_LIMIT, true, 0.9);

        assertThat(policy.decide(transientFailure, 2).action()).isEqualTo(RecoveryAction.RETRY);
        assertThat(policy.decide(transientFailure, 3).action()).isEqualTo(RecoveryAction.ESCALATE);
    }

    private static AiAnalysis analysis(Severity severity, FailureCategory category, boolean recoverable,
                                       double confidence) {
        return new AiAnalysis("cause", severity, category, "fix", recoverable, confidence, AnalysisSource.AI);
    }
}
