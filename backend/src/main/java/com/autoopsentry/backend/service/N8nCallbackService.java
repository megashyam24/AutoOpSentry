package com.autoopsentry.backend.service;

import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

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

    public void sendAiResult(String aiResult) {

        System.out.println("========================================");
        System.out.println("CALLING N8N CALLBACK");
        System.out.println("========================================");

        try {

            String response = restClient.post()
                    .uri("http://localhost:5678/webhook/autoops-ai-result")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(aiResult)
                    .retrieve()
                    .body(String.class);

            System.out.println("N8N RESPONSE:");
            System.out.println(response);

            System.out.println("N8N CALLBACK COMPLETED");

        } catch (Exception e) {

            System.err.println("========================================");
            System.err.println("N8N CALLBACK FAILED");
            System.err.println("========================================");

            System.err.println("Error type: " + e.getClass().getName());
            System.err.println("Error message: " + e.getMessage());

            e.printStackTrace();

            System.err.println("========================================");
        }
    }
}