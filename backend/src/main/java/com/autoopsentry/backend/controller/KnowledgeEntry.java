package com.autoopsentry.backend.controller;

import java.time.Instant;

import com.autoopsentry.backend.domain.Incident;
import com.autoopsentry.backend.model.FailureCategory;
import com.autoopsentry.backend.model.IncidentStatus;

/**
 * A closed incident and what fixed it, for the AI engine's retrieval (RAG). Only the fields that help
 * diagnose a similar failure; the error text is shortened.
 *
 * @param fix how it was fixed: the person's resolution note, or the automatic retry that worked
 */
public record KnowledgeEntry(
        long id,
        String workflow,
        String node,
        FailureCategory category,
        String error,
        String rootCause,
        String recommendation,
        IncidentStatus outcome,
        String fix,
        Instant closedAt) {

    static final int MAX_ERROR_CHARS = 1_500;

    public static KnowledgeEntry from(Incident i) {
        String error = i.getError();
        if (error != null && error.length() > MAX_ERROR_CHARS) {
            error = error.substring(0, MAX_ERROR_CHARS) + " [truncated]";
        }
        String fix = i.getStatus() == IncidentStatus.RECOVERED
                ? "Re-running the execution automatically fixed it" + (i.getResolutionNote() == null ? "" : ": " + i.getResolutionNote())
                : "Resolved by a person: " + i.getResolutionNote();
        return new KnowledgeEntry(i.getId(), i.getWorkflow(), i.getNode(), i.getCategory(), error,
                i.getRootCause(), i.getRecommendation(), i.getStatus(), fix, i.getClosedAt());
    }
}
