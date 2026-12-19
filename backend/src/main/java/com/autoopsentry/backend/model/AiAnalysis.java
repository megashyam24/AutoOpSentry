package com.autoopsentry.backend.model;

public record AiAnalysis(
        String rootCause,
        Severity severity,
        FailureCategory category,
        String recommendation,
        boolean recoverable,
        double confidence,
        AnalysisSource source) {

    public AiAnalysis {
        severity = severity == null ? Severity.MEDIUM : severity;
        category = category == null ? FailureCategory.UNKNOWN : category;
        confidence = Double.isNaN(confidence) ? 0.0 : Math.max(0.0, Math.min(1.0, confidence));
    }
}
