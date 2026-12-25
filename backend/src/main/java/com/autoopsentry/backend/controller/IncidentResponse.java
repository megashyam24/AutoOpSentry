package com.autoopsentry.backend.controller;

import java.time.Instant;

import com.autoopsentry.backend.domain.Incident;
import com.autoopsentry.backend.model.AnalysisSource;
import com.autoopsentry.backend.model.FailureCategory;
import com.autoopsentry.backend.model.IncidentStatus;
import com.autoopsentry.backend.model.RecoveryAction;
import com.autoopsentry.backend.model.Severity;

public record IncidentResponse(
        long id,
        String executionId,
        String workflow,
        String workflowId,
        String node,
        String error,
        String executionUrl,
        IncidentStatus status,
        Severity severity,
        FailureCategory category,
        String rootCause,
        String recommendation,
        Boolean recoverable,
        Double confidence,
        AnalysisSource analysisSource,
        java.util.List<Long> similarIncidentIds,
        RecoveryAction action,
        boolean retryAttempted,
        String decisionReason,
        String notifyError,
        String resolutionNote,
        Instant occurredAt,
        Instant receivedAt,
        Instant notifiedAt,
        Instant closedAt,
        Instant updatedAt) {

    public static IncidentResponse from(Incident i) {
        return new IncidentResponse(
                i.getId(), i.getExecutionId(), i.getWorkflow(), i.getWorkflowId(), i.getNode(), i.getError(),
                i.getExecutionUrl(), i.getStatus(), i.getSeverity(), i.getCategory(), i.getRootCause(),
                i.getRecommendation(), i.getRecoverable(), i.getConfidence(), i.getAnalysisSource(), i.getSimilarIncidentIds(), i.getAction(),
                i.isRetryAttempted() || i.getStatus() == IncidentStatus.RECOVERED, i.getDecisionReason(), i.getNotifyError(), i.getResolutionNote(), i.getOccurredAt(),
                i.getReceivedAt(), i.getNotifiedAt(), i.getClosedAt(), i.getUpdatedAt());
    }
}
