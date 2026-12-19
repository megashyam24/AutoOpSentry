package com.autoopsentry.backend.model;

public record RecoveryDecision(RecoveryAction action, String reason) {

    public static RecoveryDecision retry(String reason) {
        return new RecoveryDecision(RecoveryAction.RETRY, reason);
    }

    public static RecoveryDecision escalate(String reason) {
        return new RecoveryDecision(RecoveryAction.ESCALATE, reason);
    }
}
