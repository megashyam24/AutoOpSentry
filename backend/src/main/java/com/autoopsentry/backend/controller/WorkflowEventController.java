package com.autoopsentry.backend.controller;

import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.autoopsentry.backend.model.WorkflowFailureEvent;
import com.autoopsentry.backend.service.KafkaProducerService;

import jakarta.validation.Valid;

@RestController
@RequestMapping("/api/events")
public class WorkflowEventController {

    private static final Logger log = LoggerFactory.getLogger(WorkflowEventController.class);

    private final KafkaProducerService kafkaProducerService;

    public WorkflowEventController(KafkaProducerService kafkaProducerService) {
        this.kafkaProducerService = kafkaProducerService;
    }

    /**
     * Entry point for n8n. Answers 202 once the failure is safely on Kafka; analysis and
     * notification happen asynchronously. Answers 503 if Kafka is unavailable, so n8n shows the call failed.
     */
    @PostMapping("/workflow-failed")
    public ResponseEntity<Map<String, String>> workflowFailed(@Valid @RequestBody WorkflowFailureEvent event) {
        WorkflowFailureEvent normalized = event.normalized();
        kafkaProducerService.publish(normalized);
        log.info("Accepted failure of workflow '{}' (execution {})", normalized.workflow(), normalized.executionId());
        return ResponseEntity.accepted().body(Map.of(
                "status", "accepted",
                "executionId", normalized.executionId()));
    }
}
