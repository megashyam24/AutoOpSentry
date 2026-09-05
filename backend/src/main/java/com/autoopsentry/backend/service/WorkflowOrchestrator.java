package com.autoopsentry.backend.service;

import com.autoopsentry.backend.model.WorkflowFailureEvent;
import org.springframework.stereotype.Service;

@Service
public class WorkflowOrchestrator {

    private final AiAnalysisService aiAnalysisService;

    public WorkflowOrchestrator(AiAnalysisService aiAnalysisService) {
        this.aiAnalysisService = aiAnalysisService;
    }

    public void handleWorkflowFailure(WorkflowFailureEvent event) {

        System.out.println("========================================");
        System.out.println("AUTOOPS SENTINEL - ORCHESTRATION STARTED");
        System.out.println("========================================");

        System.out.println("Workflow     : " + event.getWorkflow());
        System.out.println("Execution ID : " + event.getExecutionId());
        System.out.println("Failed Node  : " + event.getNode());
        System.out.println("Error        : " + event.getError());

        System.out.println("----------------------------------------");
        System.out.println("Step 1: Workflow failure received");
        System.out.println("Step 2: Sending failure to AI Engine");
        System.out.println("----------------------------------------");

        try {

            String aiResponse =
                    aiAnalysisService.analyzeFailure(event);

            System.out.println("----------------------------------------");
            System.out.println("STEP 3: AI ANALYSIS COMPLETED");
            System.out.println("----------------------------------------");

            System.out.println("AI Response:");
            System.out.println(aiResponse);

            System.out.println("----------------------------------------");
            System.out.println("ORCHESTRATION STEP COMPLETED");
            System.out.println("========================================");

        } catch (Exception e) {

            System.err.println("----------------------------------------");
            System.err.println("AI ANALYSIS FAILED");
            System.err.println("----------------------------------------");

            System.err.println(
                    "Unable to process AI analysis for execution: "
                            + event.getExecutionId()
            );

            e.printStackTrace();

            System.err.println("========================================");
        }
    }
}