package com.autoopsentry.backend.service;

import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Service;

@Service
public class KafkaConsumerService {

    @KafkaListener(
        topics = "workflow-failed",
        groupId = "autoopsentry-group"
    )
    public void consumeWorkflowFailure(String message) {

        System.out.println("========================================");
        System.out.println("AUTOOPS SENTINEL - FAILURE DETECTED");
        System.out.println("========================================");
        System.out.println("Received from Kafka:");
        System.out.println(message);
        System.out.println("========================================");
    }
}