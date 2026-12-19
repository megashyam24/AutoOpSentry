package com.autoopsentry.backend.model;

public enum Severity {
    LOW, MEDIUM, HIGH, CRITICAL;

    public static Severity parse(String value, Severity fallback) {
        if (value == null) {
            return fallback;
        }
        try {
            return valueOf(value.strip().toUpperCase());
        } catch (IllegalArgumentException e) {
            return fallback;
        }
    }
}
