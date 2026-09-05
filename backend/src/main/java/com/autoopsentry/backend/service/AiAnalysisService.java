package com.autoopsentry.backend.service;

import com.autoopsentry.backend.model.WorkflowFailureEvent;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

@Service
public class AiAnalysisService {

    private final RestClient restClient;

    public AiAnalysisService() {
        this.restClient = RestClient
                .builder()
                .baseUrl("http://localhost:5000")
                .build();
    }

    public String analyzeFailure(WorkflowFailureEvent event) {

        return restClient.post()
                .uri("/analyze")
                .contentType(MediaType.APPLICATION_JSON)
                .body(event)
                .retrieve()
                .body(String.class);
    }
}