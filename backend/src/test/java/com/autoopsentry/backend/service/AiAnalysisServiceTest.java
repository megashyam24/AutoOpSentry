package com.autoopsentry.backend.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

import com.autoopsentry.backend.TestProperties;
import com.autoopsentry.backend.config.SentinelProperties;
import com.autoopsentry.backend.model.AiAnalysis;
import com.autoopsentry.backend.model.AnalysisSource;
import com.autoopsentry.backend.model.FailureCategory;
import com.autoopsentry.backend.model.Severity;
import com.autoopsentry.backend.model.WorkflowFailureEvent;

import tools.jackson.databind.json.JsonMapper;

class AiAnalysisServiceTest {

    private final JsonMapper jsonMapper = JsonMapper.builder().build();

    private AiAnalysisService service(String baseUrl) {
        SentinelProperties properties = TestProperties.withAiEngine(baseUrl);
        return new AiAnalysisService(RestClient.builder().baseUrl(baseUrl).build(), jsonMapper,
                new RuleBasedAnalyzer(), properties);
    }

    @Test
    void parsesFullEngineResponse() {
        AiAnalysis analysis = service("http://unused").parse("""
                {"workflow":"wf","executionId":"1","analysis":{
                  "rootCause":"Gmail rate limit","severity":"high","category":"RATE_LIMIT",
                  "recommendation":"Wait and retry","recoverable":true,"confidence":0.92}}
                """);

        assertThat(analysis.rootCause()).isEqualTo("Gmail rate limit");
        assertThat(analysis.severity()).isEqualTo(Severity.HIGH);
        assertThat(analysis.category()).isEqualTo(FailureCategory.RATE_LIMIT);
        assertThat(analysis.recoverable()).isTrue();
        assertThat(analysis.confidence()).isEqualTo(0.92);
        assertThat(analysis.source()).isEqualTo(AnalysisSource.AI);
    }

    @Test
    void toleratesV1ShapedResponseAndOutOfRangeValues() {
        AiAnalysis analysis = service("http://unused").parse("""
                {"analysis":{"rootCause":"x","severity":"SEVERE","recommendation":"y","confidence":7}}
                """);

        assertThat(analysis.severity()).isEqualTo(Severity.MEDIUM);
        assertThat(analysis.category()).isEqualTo(FailureCategory.UNKNOWN);
        assertThat(analysis.recoverable()).isFalse();
        assertThat(analysis.confidence()).isEqualTo(1.0);
    }

    @Test
    void readsSimilarPastIncidentsAndIgnoresJunk() {
        AiAnalysis analysis = service("http://unused").parse("""
                {"analysis":{"rootCause":"Timed out","severity":"MEDIUM","category":"TIMEOUT",
                 "recommendation":"Retry","recoverable":true,"confidence":0.9},
                 "similarIncidents":[{"id":12,"similarity":0.91},{"id":"x"},{"similarity":0.8},{"id":7}]}
                """);
        assertThat(analysis.similarIncidentIds()).containsExactly(12L, 7L);

        AiAnalysis without = service("http://unused").parse("""
                {"analysis":{"rootCause":"x","severity":"LOW","category":"CODE","recommendation":"y",
                 "recoverable":false,"confidence":0.5}}
                """);
        assertThat(without.similarIncidentIds()).isEmpty();
    }

    @Test
    void rejectsResponseWithoutAnalysis() {
        assertThatThrownBy(() -> service("http://unused").parse("{\"error\":\"AI analysis failed\"}"))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void fallsBackToRulesWhenEngineIsUnreachable() {
        // Port 1 is reserved and closed: the connection is refused immediately.
        AiAnalysis analysis = service("http://127.0.0.1:1").analyze(new WorkflowFailureEvent(
                "wf", null, "1", "HTTP Request", "connect ECONNREFUSED 10.0.0.5:443", null, null));

        assertThat(analysis.source()).isEqualTo(AnalysisSource.RULES);
        assertThat(analysis.category()).isEqualTo(FailureCategory.NETWORK);
    }
}
