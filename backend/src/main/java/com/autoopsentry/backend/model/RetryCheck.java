package com.autoopsentry.backend.model;

/**
 * What the recovery rules say about retrying an incident now, without doing it.
 *
 * @param allowed      true only if every retry rule passes
 * @param reason       the rule that decided, in plain words
 * @param retriesSpent automatic retries already requested for the same workflow and node in the window
 */
public record RetryCheck(long incidentId, boolean allowed, String reason, IncidentStatus status,
                         long retriesSpent, int maxRetries) {
}
