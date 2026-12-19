package com.autoopsentry.backend.service;

import java.util.LinkedHashMap;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import com.autoopsentry.backend.config.SentinelProperties;
import com.autoopsentry.backend.domain.Incident;
import com.autoopsentry.backend.model.AiAnalysis;

import tools.jackson.databind.json.JsonMapper;

/** Sends the diagnosis and the recovery decision back to n8n, which alerts or retries. */
@Service
public class N8nCallbackService {

    private static final Logger log = LoggerFactory.getLogger(N8nCallbackService.class);

    private final RestClient restClient;
    private final JsonMapper jsonMapper;
    private final SentinelProperties properties;

    public N8nCallbackService(@Qualifier("n8nRestClient") RestClient restClient,
                              JsonMapper jsonMapper,
                              SentinelProperties properties) {
        this.restClient = restClient;
        this.jsonMapper = jsonMapper;
        this.properties = properties;
    }

    /** @throws RuntimeException if n8n cannot be reached or answers with an error */
    public void send(Incident incident) {
        String payload = jsonMapper.writeValueAsString(buildPayload(incident));
        restClient.post()
                .uri(properties.n8n().callbackUrl())
                .contentType(MediaType.APPLICATION_JSON)
                .body(payload)
                .retrieve()
                .toBodilessEntity();
        log.info("n8n notified: incident {} -> {}", incident.getId(), incident.getAction());
    }

    Map<String, Object> buildPayload(Incident incident) {
        AiAnalysis analysis = incident.analysis();
        String incidentUrl = properties.publicBaseUrl() + "/api/incidents/" + incident.getId();

        Map<String, Object> analysisJson = new LinkedHashMap<>();
        if (analysis != null) {
            analysisJson.put("rootCause", analysis.rootCause());
            analysisJson.put("severity", analysis.severity());
            analysisJson.put("category", analysis.category());
            analysisJson.put("recommendation", analysis.recommendation());
            analysisJson.put("recoverable", analysis.recoverable());
            analysisJson.put("confidence", analysis.confidence());
            analysisJson.put("source", analysis.source());
        }

        Map<String, Object> aiResult = new LinkedHashMap<>();
        aiResult.put("workflow", incident.getWorkflow());
        aiResult.put("executionId", incident.getExecutionId());
        aiResult.put("analysis", analysisJson);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("incidentId", incident.getId());
        payload.put("workflow", incident.getWorkflow());
        payload.put("workflowId", incident.getWorkflowId());
        payload.put("executionId", incident.getExecutionId());
        payload.put("node", incident.getNode());
        payload.put("error", incident.getError());
        payload.put("executionUrl", incident.getExecutionUrl());
        payload.put("action", incident.getAction());
        payload.put("decisionReason", incident.getDecisionReason());
        payload.put("analysis", analysisJson);
        payload.put("incidentUrl", incidentUrl);
        // After a retry, n8n posts {"success": true|false, "note": "..."} here to close the loop.
        payload.put("recoveryCallbackUrl", incidentUrl + "/recovery-result");
        // Same shape v1 sent, so existing expressions like {{$json.body.aiResult.analysis.severity}} keep working.
        payload.put("aiResult", aiResult);
        return payload;
    }
}
