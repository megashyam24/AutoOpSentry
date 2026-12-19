package com.autoopsentry.backend.model;

import java.time.Instant;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * A failure reported by n8n (typically from an Error Trigger workflow).
 * Only {@code workflow} and {@code error} are mandatory: failures inside a trigger node
 * arrive without an execution id or a last-executed node.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record WorkflowFailureEvent(
        @NotBlank @Size(max = 255) String workflow,
        @Size(max = 255) String workflowId,
        @Size(max = 255) String executionId,
        @Size(max = 255) String node,
        @NotBlank String error,
        @Size(max = 2048) String executionUrl,
        Instant occurredAt) {

    public static final String UNKNOWN_NODE = "unknown";

    /** Fills in the identifiers a failure needs to be tracked, keeping everything else. */
    public WorkflowFailureEvent normalized() {
        return new WorkflowFailureEvent(
                workflow.strip(),
                workflowId,
                isBlank(executionId) ? "untracked-" + java.util.UUID.randomUUID() : executionId.strip(),
                isBlank(node) ? UNKNOWN_NODE : node.strip(),
                error,
                executionUrl,
                occurredAt == null ? Instant.now() : occurredAt);
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
