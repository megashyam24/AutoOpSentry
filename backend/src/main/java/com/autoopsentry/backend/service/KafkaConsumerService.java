package com.autoopsentry.backend.service;

import java.util.Set;

import org.slf4j.MDC;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Service;

import com.autoopsentry.backend.model.WorkflowFailureEvent;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

@Service
public class KafkaConsumerService {

    private final JsonMapper jsonMapper;
    private final Validator validator;
    private final WorkflowOrchestrator orchestrator;

    public KafkaConsumerService(JsonMapper jsonMapper, Validator validator, WorkflowOrchestrator orchestrator) {
        this.jsonMapper = jsonMapper;
        this.validator = validator;
        this.orchestrator = orchestrator;
    }

    /**
     * Exceptions thrown from here go to the Kafka error handler: retried, then parked on the
     * dead-letter topic (see KafkaConfig). Malformed records go straight to the dead-letter topic.
     */
    @KafkaListener(
            topics = "${sentinel.topics.workflow-failed}",
            groupId = "${spring.kafka.consumer.group-id}",
            concurrency = "${sentinel.consumer-concurrency:1}")
    public void consumeWorkflowFailure(String message) {
        WorkflowFailureEvent event = parse(message);
        MDC.put("executionId", event.executionId());
        try {
            orchestrator.handleWorkflowFailure(event);
        } finally {
            MDC.remove("executionId");
        }
    }

    WorkflowFailureEvent parse(String message) {
        WorkflowFailureEvent event;
        try {
            event = jsonMapper.readValue(message, WorkflowFailureEvent.class);
        } catch (JacksonException e) {
            throw new InvalidEventException("Record is not a valid workflow failure event", e);
        }
        if (event == null) {
            throw new InvalidEventException("Record is empty", null);
        }
        Set<ConstraintViolation<WorkflowFailureEvent>> violations = validator.validate(event);
        if (!violations.isEmpty()) {
            ConstraintViolation<WorkflowFailureEvent> first = violations.iterator().next();
            throw new InvalidEventException(
                    "Invalid event: " + first.getPropertyPath() + " " + first.getMessage(), null);
        }
        // Events published by this app are already normalized; records from other producers may not be.
        return event.normalized();
    }
}
