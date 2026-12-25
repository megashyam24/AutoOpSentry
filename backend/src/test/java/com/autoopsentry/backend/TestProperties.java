package com.autoopsentry.backend;

import java.time.Duration;
import java.util.List;

import com.autoopsentry.backend.config.SentinelProperties;

public final class TestProperties {

    private TestProperties() {
    }

    public static SentinelProperties defaults() {
        return withAiEngine("http://127.0.0.1:5000");
    }

    public static SentinelProperties withAiEngine(String baseUrl) {
        return new SentinelProperties(
                "http://sentinel.test",
                new SentinelProperties.Topics("workflow-failed", "workflow-failed.DLT", 1),
                new SentinelProperties.AiEngine(baseUrl, Duration.ofSeconds(1), Duration.ofSeconds(1), 2, Duration.ZERO),
                new SentinelProperties.N8n("http://n8n.test/webhook/autoops-ai-result", Duration.ofSeconds(1)),
                new SentinelProperties.Recovery(0.7, 3, Duration.ofHours(1), Duration.ZERO),
                new SentinelProperties.Cors(List.of("*")));
    }
}
