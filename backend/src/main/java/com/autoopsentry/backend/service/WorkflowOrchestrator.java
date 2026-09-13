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

        System.out.println("AutoOps Sentinel: Orchestration started");
        System.out.println("Workflow     : " + event.getWorkflow());
        System.out.println("Execution ID : " + event.getExecutionId());
        System.out.println("Failed Node  : " + event.getNode());
        System.out.println("Error        : " + event.getError());

        try {

            System.out.println("Step 1: Failure received successfully");

            System.out.println("Step 2: Sending failure to AI Engine");

            String aiResponse =
                    aiAnalysisService.analyzeFailure(event);

            System.out.println("Step 3: AI analysis completed successfully");
            System.out.println("AI Response: " + aiResponse);

            System.out.println("Step 4: Sending AI result to n8n");

            n8nCallbackService.sendAiResult(event, aiResponse);

            System.out.println("Step 5: AI result sent to n8n successfully");

            System.out.println("AutoOps Sentinel: Orchestration completed successfully");

        } catch (Exception e) {

            System.err.println(
                    "AutoOps Sentinel: Orchestration failed for execution "
                            + event.getExecutionId()
            );

            System.err.println("Failure reason: " + e.getMessage());

            e.printStackTrace();
        }
    }
}