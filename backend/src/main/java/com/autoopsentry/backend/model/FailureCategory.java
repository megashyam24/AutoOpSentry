package com.autoopsentry.backend.model;

/**
 * What kind of failure happened. Only transient categories are ever eligible for an
 * automatic retry, whatever the AI says: retrying a bad credential or a code bug
 * just fails again and can make things worse (locked accounts, duplicated side effects).
 */
public enum FailureCategory {
    NETWORK(true),
    TIMEOUT(true),
    RATE_LIMIT(true),
    EXTERNAL_SERVICE(true),
    AUTHENTICATION(false),
    PERMISSION(false),
    VALIDATION(false),
    NOT_FOUND(false),
    CONFIGURATION(false),
    CODE(false),
    UNKNOWN(false);

    private final boolean transientFailure;

    FailureCategory(boolean transientFailure) {
        this.transientFailure = transientFailure;
    }

    public boolean isTransient() {
        return transientFailure;
    }

    public static FailureCategory parse(String value) {
        if (value == null) {
            return UNKNOWN;
        }
        try {
            return valueOf(value.strip().toUpperCase().replace(' ', '_').replace('-', '_'));
        } catch (IllegalArgumentException e) {
            return UNKNOWN;
        }
    }
}
