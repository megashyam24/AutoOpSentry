package com.autoopsentry.backend.service;

import com.autoopsentry.backend.model.RetryCheck;

/** A retry was requested but the recovery rules do not allow it. */
public class RetryRefusedException extends RuntimeException {

    private final transient RetryCheck check;

    public RetryRefusedException(RetryCheck check) {
        super("Retry refused: " + check.reason());
        this.check = check;
    }

    public RetryCheck check() {
        return check;
    }
}
