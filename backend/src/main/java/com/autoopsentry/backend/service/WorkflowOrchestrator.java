package com.autoopsentry.backend.service;

import com.autoopsentry.backend.model.WorkflowFailureEvent;
import org.springframework.stereotype.Service;

@Service
public class WorkflowOrchestrator {

    private final AiAnalysisService aiAnalysisService;
    private final N8nCallbackService n8nCallbackService;

    public WorkflowOrchestrator(
            AiAnalysisService aiAnalysisService,
            N8nCallbackService n8nCallbackService) {

        this.aiAnalysisService = aiAnalysisService;
        this.n8nCallbackService = n8nCallbackService;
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
            System.out.println("STEP 4: Sending AI result to n8n");
            System.out.println("----------------------------------------");

            n8nCallbackService.sendAiResult(aiResponse);

            System.out.println("AI RESULT SENT TO N8N");

            System.out.println("----------------------------------------");
            System.out.println("ORCHESTRATION STEP COMPLETED");
            System.out.println("========================================");

        } catch (Exception e) {

            System.err.println("----------------------------------------");
            System.err.println("AI ANALYSIS / CALLBACK FAILED");
            System.err.println("----------------------------------------");

            System.err.println(
                    "Unable to process workflow failure for execution: "
                            + event.getExecutionId()
            );

            e.printStackTrace();

            System.err.println("========================================");
        }
    }
}