package com.autoopsentry.backend.controller;

import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/events")
public class WorkflowEventController {

    @PostMapping("/workflow-failed")
    public String workflowFailed(@RequestBody String event) {

        System.out.println("Received workflow failure:");
        System.out.println(event);

        return "Workflow failure received by AutoOpsentry";
    }
}