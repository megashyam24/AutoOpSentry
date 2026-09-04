package com.autoopsentry.backend.controller;

import com.autoopsentry.backend.service.KafkaProducerService;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/events")
public class WorkflowEventController {

    private final KafkaProducerService kafkaProducerService;

    public WorkflowEventController(KafkaProducerService kafkaProducerService) {
        this.kafkaProducerService = kafkaProducerService;
    }

    @PostMapping("/workflow-failed")
    public String workflowFailed(@RequestBody String event) {

        System.out.println("Received workflow failure:");
        System.out.println(event);

        kafkaProducerService.sendWorkflowFailure(event);

        return "Workflow failure received and published to Kafka";
    }
}