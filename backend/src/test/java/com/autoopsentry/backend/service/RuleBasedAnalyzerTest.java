package com.autoopsentry.backend.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.autoopsentry.backend.model.AiAnalysis;
import com.autoopsentry.backend.model.AnalysisSource;
import com.autoopsentry.backend.model.FailureCategory;
import com.autoopsentry.backend.model.WorkflowFailureEvent;

class RuleBasedAnalyzerTest {

    private final RuleBasedAnalyzer analyzer = new RuleBasedAnalyzer();

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "Request failed with status code 429                 | RATE_LIMIT       | true",
            "You exceeded your current quota exceeded            | RATE_LIMIT       | true",
            "ETIMEDOUT connect 10.0.0.1:443                      | TIMEOUT          | true",
            "The connection timed out, consider setting timeout  | TIMEOUT          | true",
            "connect ECONNREFUSED 127.0.0.1:5432                 | NETWORK          | true",
            "getaddrinfo ENOTFOUND api.example.com               | NETWORK          | true",
            "503 Service Unavailable                             | EXTERNAL_SERVICE | true",
            "401 Unauthorized - invalid api key                  | AUTHENTICATION   | false",
            "Forbidden - perhaps check your credentials?         | PERMISSION       | false",
            "The resource you are requesting could not be found (404) | NOT_FOUND   | false",
            "TypeError: Cannot read properties of undefined      | CODE             | false",
            "Bad request - please check your parameters (400)    | VALIDATION       | false",
            "Something odd happened                              | UNKNOWN          | false",
    })
    void classifiesCommonN8nErrors(String error, FailureCategory expected, boolean recoverable) {
        AiAnalysis analysis = analyzer.analyze(event(error));

        assertThat(analysis.category()).isEqualTo(expected);
        assertThat(analysis.recoverable()).isEqualTo(recoverable);
        assertThat(analysis.source()).isEqualTo(AnalysisSource.RULES);
        assertThat(analysis.rootCause()).isNotBlank();
        assertThat(analysis.recommendation()).isNotBlank();
    }

    private static WorkflowFailureEvent event(String error) {
        return new WorkflowFailureEvent("Job Finder", null, "1", "HTTP Request", error, null, null);
    }
}
