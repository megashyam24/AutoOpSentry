package com.autoopsentry.backend.service;

import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import com.autoopsentry.backend.model.WorkflowFailureEvent;

import java.time.Duration;

@Service
public class N8nCallbackService {

    private final RestClient restClient;

    public N8nCallbackService() {

        this.restClient = RestClient
                .builder()
                .requestFactory(
                        new org.springframework.http.client.SimpleClientHttpRequestFactory() {{
                            setConnectTimeout(Duration.ofSeconds(10));
                            setReadTimeout(Duration.ofSeconds(10));
                        }}
                )
                .build();
    }

public void sendAiResult(WorkflowFailureEvent event, String aiResult) {

    System.out.println("========================================");
    System.out.println("CALLING N8N CALLBACK");
    System.out.println("========================================");

    try {

        String payload = """
                {
                  "workflow": "%s",
                  "executionId": "%s",
                  "node": "%s",
                  "error": "%s",
                  "aiResult": %s
                }
                """.formatted(
                escapeJson(event.getWorkflow()),
                escapeJson(event.getExecutionId()),
                escapeJson(event.getNode()),
                escapeJson(event.getError()),
                aiResult
        );

        String response = restClient.post()
                .uri("http://localhost:5678/webhook/autoops-ai-result")
                .contentType(MediaType.APPLICATION_JSON)
                .body(payload)
                .retrieve()
                .body(String.class);

        System.out.println("N8N RESPONSE:");
        System.out.println(response);
        System.out.println("N8N CALLBACK COMPLETED");

    } catch (Exception e) {

        System.err.println("========================================");
        System.err.println("N8N CALLBACK FAILED");
        System.err.println("========================================");

        e.printStackTrace();

        System.err.println("========================================");
    }
}

private String escapeJson(String value) {
    if (value == null) {
        return "";
    }

    return value
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\n", "\\n")
            .replace("\r", "\\r");
}
}