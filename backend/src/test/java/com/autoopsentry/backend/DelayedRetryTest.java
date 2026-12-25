package com.autoopsentry.backend;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import com.autoopsentry.backend.model.AiAnalysis;
import com.autoopsentry.backend.model.AnalysisSource;
import com.autoopsentry.backend.model.FailureCategory;
import com.autoopsentry.backend.model.IncidentStatus;
import com.autoopsentry.backend.model.RecoveryAction;
import com.autoopsentry.backend.model.Severity;
import com.autoopsentry.backend.model.WorkflowFailureEvent;
import com.autoopsentry.backend.repository.IncidentRepository;
import com.autoopsentry.backend.service.AiAnalysisService;
import com.autoopsentry.backend.service.KafkaProducerService;
import com.autoopsentry.backend.service.N8nCallbackService;
import com.autoopsentry.backend.service.WorkflowOrchestrator;

/** A retry is requested from n8n only after the configured delay, so a short outage can clear first. */
@SpringBootTest(properties = "sentinel.recovery.retry-delay=400ms")
@ActiveProfiles("test")
class DelayedRetryTest {

    @Autowired
    WorkflowOrchestrator orchestrator;

    @Autowired
    IncidentRepository repository;

    @MockitoBean
    KafkaProducerService producer;

    @MockitoBean
    AiAnalysisService aiAnalysis;

    @MockitoBean
    N8nCallbackService n8n;

    @Test
    void retryIsSentAfterTheDelayAndEscalationsAreNot() {
        when(aiAnalysis.analyze(any())).thenReturn(new AiAnalysis(
                "Upstream timed out", Severity.MEDIUM, FailureCategory.TIMEOUT, "Retry", true, 0.9, AnalysisSource.AI));

        orchestrator.handleWorkflowFailure(new WorkflowFailureEvent(
                "Demo", "wf-1", "delayed-1", "HTTP Request", "ETIMEDOUT", null, null).normalized());

        // Decided, but n8n has not been asked yet
        var waiting = repository.findByExecutionId("delayed-1").orElseThrow();
        assertThat(waiting.getAction()).isEqualTo(RecoveryAction.RETRY);
        assertThat(waiting.getStatus()).isEqualTo(IncidentStatus.ANALYZING);
        verify(n8n, never()).send(any());

        // After the delay the retry goes out and the incident moves on
        verify(n8n, timeout(3000)).send(any());
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(3)).untilAsserted(() ->
                assertThat(repository.findByExecutionId("delayed-1").orElseThrow().getStatus())
                        .isEqualTo(IncidentStatus.RETRY_REQUESTED));
    }
}
