package com.autoopsentry.backend.service;

import com.autoopsentry.backend.model.WorkflowFailureEvent;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Service;

@Service
public class KafkaConsumerService {

    private final ObjectMapper objectMapper;
    private final WorkflowOrchestrator workflowOrchestrator;

    public KafkaConsumerService(
            ObjectMapper objectMapper,
            WorkflowOrchestrator workflowOrchestrator) {

        this.objectMapper = objectMapper;
        this.workflowOrchestrator = workflowOrchestrator;
    }

    @KafkaListener(
            topics = "workflow-failed",
            groupId = "autoopsentry-group"
    )
    public void consumeWorkflowFailure(String message) {

        try {

            WorkflowFailureEvent event =
                    objectMapper.readValue(
                            message,
                            WorkflowFailureEvent.class
                    );

            System.out.println("Received workflow failure:");
            System.out.println(message);

            workflowOrchestrator.handleWorkflowFailure(event);

        } catch (Exception e) {

            System.err.println(
                    "Failed to process workflow failure event:"
            );

            System.err.println(message);
            e.printStackTrace();
        }
    }
}