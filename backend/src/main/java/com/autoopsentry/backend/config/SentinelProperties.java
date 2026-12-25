package com.autoopsentry.backend.config;

import java.time.Duration;
import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * All externally tunable settings, bound from the {@code sentinel.*} namespace.
 * Every value can be overridden with an environment variable, e.g.
 * {@code SENTINEL_AI_ENGINE_BASE_URL} or {@code SENTINEL_N8N_CALLBACK_URL}.
 */
@ConfigurationProperties(prefix = "sentinel")
public record SentinelProperties(
        @DefaultValue("http://localhost:8080") String publicBaseUrl,
        @DefaultValue Topics topics,
        @DefaultValue AiEngine aiEngine,
        @DefaultValue N8n n8n,
        @DefaultValue Recovery recovery,
        @DefaultValue Cors cors) {

    public record Topics(
            @DefaultValue("workflow-failed") String workflowFailed,
            @DefaultValue("workflow-failed.DLT") String deadLetter,
            @DefaultValue("3") int partitions) {
    }

    public record AiEngine(
            @DefaultValue("http://localhost:5000") String baseUrl,
            @DefaultValue("5s") Duration connectTimeout,
            @DefaultValue("60s") Duration readTimeout,
            @DefaultValue("2") int maxAttempts,
            @DefaultValue("1s") Duration retryBackoff) {
    }

    public record N8n(
            @DefaultValue("http://localhost:5678/webhook/autoops-ai-result") String callbackUrl,
            @DefaultValue("10s") Duration timeout) {
    }

    public record Recovery(
            /* Minimum analysis confidence required before an automatic retry is allowed. */
            @DefaultValue("0.7") double minConfidence,
            /* How many similar failures (same workflow + node) may be auto-retried per window. */
            @DefaultValue("3") int maxRetriesPerWindow,
            @DefaultValue("1h") Duration window,
            /* Wait this long before asking n8n to retry, so a short outage has time to clear (0 = at once). */
            @DefaultValue("15s") Duration retryDelay) {
    }

    public record Cors(@DefaultValue("*") List<String> allowedOrigins) {
    }
}
