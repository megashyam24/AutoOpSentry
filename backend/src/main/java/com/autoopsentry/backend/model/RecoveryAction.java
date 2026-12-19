package com.autoopsentry.backend.model;

public enum RecoveryAction {
    /** Safe to re-run the execution automatically. */
    RETRY,
    /** A person has to look at it. */
    ESCALATE
}
