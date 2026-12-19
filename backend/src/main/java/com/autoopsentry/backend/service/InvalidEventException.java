package com.autoopsentry.backend.service;

/** A Kafka record that can never be processed (not JSON, or missing required fields). */
public class InvalidEventException extends RuntimeException {

    public InvalidEventException(String message, Throwable cause) {
        super(message, cause);
    }
}
