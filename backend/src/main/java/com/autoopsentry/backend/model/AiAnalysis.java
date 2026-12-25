package com.autoopsentry.backend.model;

import java.util.List;

public record AiAnalysis(
        String rootCause,
        Severity severity,
        FailureCategory category,
        String recommendation,
        boolean recoverable,
        double confidence,
        AnalysisSource source,
        /* Past incidents (closed, with a known fix) the AI was shown as context; empty for rules. */
        List<Long> similarIncidentIds) {

    public AiAnalysis(String rootCause, Severity severity, FailureCategory category, String recommendation,
                      boolean recoverable, double confidence, AnalysisSource source) {
        this(rootCause, severity, category, recommendation, recoverable, confidence, source, List.of());
    }

    public AiAnalysis {
        similarIncidentIds = similarIncidentIds == null ? List.of() : List.copyOf(similarIncidentIds);
        severity = severity == null ? Severity.MEDIUM : severity;
        category = category == null ? FailureCategory.UNKNOWN : category;
        confidence = Double.isNaN(confidence) ? 0.0 : Math.max(0.0, Math.min(1.0, confidence));
    }
}
