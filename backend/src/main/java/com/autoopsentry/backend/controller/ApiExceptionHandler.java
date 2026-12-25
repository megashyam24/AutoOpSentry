package com.autoopsentry.backend.controller;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import com.autoopsentry.backend.service.EventPublishException;
import com.autoopsentry.backend.service.IncidentNotFoundException;
import com.autoopsentry.backend.service.InvestigationService.InvestigationUnavailableException;
import com.autoopsentry.backend.service.RetryRefusedException;

/** Maps domain errors to RFC 9457 problem responses. Validation errors are handled by Spring. */
@RestControllerAdvice
public class ApiExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    @ExceptionHandler(IncidentNotFoundException.class)
    ProblemDetail notFound(IncidentNotFoundException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, e.getMessage());
    }

    @ExceptionHandler(IllegalStateException.class)
    ProblemDetail conflict(IllegalStateException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
    }

    /** The recovery rules said no: 409 with the reason, so the caller (often the AI agent) can explain it. */
    @ExceptionHandler(RetryRefusedException.class)
    ProblemDetail retryRefused(RetryRefusedException e) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
        problem.setProperty("allowed", false);
        problem.setProperty("reason", e.check().reason());
        problem.setProperty("status", e.check().status());
        return problem;
    }

    @ExceptionHandler(InvestigationUnavailableException.class)
    ProblemDetail investigationUnavailable(InvestigationUnavailableException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, e.getMessage());
    }

    @ExceptionHandler(EventPublishException.class)
    ProblemDetail unavailable(EventPublishException e) {
        log.error("Could not publish failure event: {}", e.getMessage());
        return ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE,
                "The event queue is unavailable; the failure was not recorded. Retry the request.");
    }
}
