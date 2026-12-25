package com.autoopsentry.backend.service;

import java.util.LinkedHashMap;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

import com.autoopsentry.backend.config.SentinelProperties;
import com.autoopsentry.backend.model.AiAnalysis;
import com.autoopsentry.backend.model.AnalysisSource;
import com.autoopsentry.backend.model.FailureCategory;
import com.autoopsentry.backend.model.Severity;
import com.autoopsentry.backend.model.WorkflowFailureEvent;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Asks the AI engine to diagnose a failure. Never throws: if the engine is down, slow or
 * returns something unusable after the configured attempts, the rule-based analyzer answers.
 */
@Service
public class AiAnalysisService {

    private static final Logger log = LoggerFactory.getLogger(AiAnalysisService.class);

    private final RestClient restClient;
    private final JsonMapper jsonMapper;
    private final RuleBasedAnalyzer fallback;
    private final SentinelProperties.AiEngine settings;

    public AiAnalysisService(@Qualifier("aiEngineRestClient") RestClient restClient,
                             JsonMapper jsonMapper,
                             RuleBasedAnalyzer fallback,
                             SentinelProperties properties) {
        this.restClient = restClient;
        this.jsonMapper = jsonMapper;
        this.fallback = fallback;
        this.settings = properties.aiEngine();
    }

    public AiAnalysis analyze(WorkflowFailureEvent event) {
        int attempts = Math.max(1, settings.maxAttempts());
        for (int attempt = 1; attempt <= attempts; attempt++) {
            try {
                return callEngine(event);
            } catch (HttpClientErrorException e) {
                // 4xx: the request is wrong, or the engine has no AI configured. Retrying will not help.
                log.warn("AI engine rejected the request ({}); using rule-based analysis", e.getStatusCode());
                break;
            } catch (RuntimeException e) {
                log.warn("AI engine attempt {}/{} failed: {}", attempt, attempts, e.getMessage());
                if (attempt < attempts && !sleep(settings.retryBackoff().toMillis() * attempt)) {
                    break;
                }
            }
        }
        return fallback.analyze(event);
    }

    private AiAnalysis callEngine(WorkflowFailureEvent event) {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("workflow", event.workflow());
        request.put("executionId", event.executionId());
        request.put("node", event.node());
        request.put("error", event.error());
        if (event.workflowId() != null) {
            request.put("workflowId", event.workflowId());
        }

        String body = restClient.post()
                .uri("/analyze")
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON)
                .body(jsonMapper.writeValueAsString(request))
                .retrieve()
                .body(String.class);

        return parse(body);
    }

    /** Reads the engine's {@code analysis} object, tolerating missing or odd values. */
    AiAnalysis parse(String body) {
        JsonNode root = jsonMapper.readTree(body == null ? "" : body);
        JsonNode analysis = root.path("analysis");
        if (!analysis.isObject()) {
            throw new IllegalStateException("AI engine response has no analysis object");
        }
        String rootCause = text(analysis, "rootCause");
        if (rootCause == null) {
            throw new IllegalStateException("AI engine analysis has no rootCause");
        }
        FailureCategory category = FailureCategory.parse(text(analysis, "category"));
        JsonNode recoverable = analysis.path("recoverable");
        return new AiAnalysis(
                rootCause,
                Severity.parse(text(analysis, "severity"), Severity.MEDIUM),
                category,
                text(analysis, "recommendation"),
                recoverable.isBoolean() ? recoverable.booleanValue() : category.isTransient(),
                analysis.path("confidence").asDouble(0.0),
                AnalysisSource.AI,
                similarIncidentIds(root.path("similarIncidents")));
    }

    private static java.util.List<Long> similarIncidentIds(JsonNode similar) {
        java.util.List<Long> ids = new java.util.ArrayList<>();
        if (similar.isArray()) {
            for (JsonNode item : similar) {
                JsonNode id = item.path("id");
                if (id.isIntegralNumber() && ids.size() < 10) {
                    ids.add(id.longValue());
                }
            }
        }
        return ids;
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) {
            return null;
        }
        String text = value.asString().strip();
        return text.isEmpty() ? null : text;
    }

    private static boolean sleep(long millis) {
        try {
            Thread.sleep(millis);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
