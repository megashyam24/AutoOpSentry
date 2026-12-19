package com.autoopsentry.backend.model;

public enum IncidentStatus {
    RECEIVED,
    ANALYZING,
    /** n8n was told to retry; waiting for it to report the outcome. */
    RETRY_REQUESTED,
    /** n8n was told to alert a person. */
    ESCALATED,
    /** The analysis is done but n8n could not be reached; reprocess to try again. */
    NOTIFY_FAILED,
    /** n8n reported that the retry succeeded. */
    RECOVERED,
    /** Closed by a person. */
    RESOLVED;

    public boolean isOpen() {
        return this != RECOVERED && this != RESOLVED;
    }
}
