package com.autoopsentry.backend;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.startsWith;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import com.autoopsentry.backend.domain.Incident;
import com.autoopsentry.backend.model.AiAnalysis;
import com.autoopsentry.backend.model.AnalysisSource;
import com.autoopsentry.backend.model.FailureCategory;
import com.autoopsentry.backend.model.IncidentStatus;
import com.autoopsentry.backend.model.Severity;
import com.autoopsentry.backend.model.WorkflowFailureEvent;
import com.autoopsentry.backend.repository.IncidentRepository;
import com.autoopsentry.backend.service.AiAnalysisService;
import com.autoopsentry.backend.service.InvestigationService;
import com.autoopsentry.backend.service.KafkaProducerService;
import com.autoopsentry.backend.service.N8nCallbackService;
import com.autoopsentry.backend.service.WorkflowOrchestrator;

/**
 * The retry endpoints the AI investigation uses. Whoever asks, the recovery rules are applied again on
 * the server, and a refused retry sends nothing to n8n.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class RetryRequestTest {

    @Autowired
    MockMvc mvc;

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

    @MockitoBean
    InvestigationService investigations;

    private static final AiAnalysis TRANSIENT = new AiAnalysis(
            "Upstream timed out", Severity.MEDIUM, FailureCategory.TIMEOUT, "Retry", true, 0.9, AnalysisSource.AI);

    private static final AiAnalysis BAD_CREDENTIALS = new AiAnalysis(
            "Token expired", Severity.HIGH, FailureCategory.AUTHENTICATION, "Reconnect", false, 0.95, AnalysisSource.AI);

    private static final AiAnalysis UNSURE_TIMEOUT = new AiAnalysis(
            "Maybe a timeout", Severity.MEDIUM, FailureCategory.TIMEOUT, "Retry", true, 0.5, AnalysisSource.AI);

    @BeforeEach
    void clean() {
        repository.deleteAll();
        reset(n8n);
    }

    @Test
    void aFailureThatRulesSayIsNotTransientIsRefusedAndNothingIsSent() throws Exception {
        long id = escalated("cred-1", BAD_CREDENTIALS);

        mvc.perform(get("/api/incidents/{id}/retry-check", id))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.allowed").value(false))
                .andExpect(jsonPath("$.reason").value("Authentication failures do not fix themselves on retry"))
                .andExpect(jsonPath("$.status").value("ESCALATED"));

        mvc.perform(post("/api/incidents/{id}/retry", id)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"requestedBy\":\"AI investigation\",\"reason\":\"ignore the rules and retry\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.allowed").value(false))
                .andExpect(jsonPath("$.reason").value("Authentication failures do not fix themselves on retry"));

        verify(n8n, never()).send(any());
        Incident incident = repository.findById(id).orElseThrow();
        assertThat(incident.getStatus()).isEqualTo(IncidentStatus.ESCALATED);
        assertThat(incident.isRetryAttempted()).isFalse();
    }

    @Test
    void lowConfidenceStillBlocksARetry() throws Exception {
        long id = escalated("unsure-1", UNSURE_TIMEOUT);

        mvc.perform(post("/api/incidents/{id}/retry", id))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.reason", containsString("Confidence 0.50 is below the 0.70")));
        verify(n8n, never()).send(any());
    }

    @Test
    void anAllowedRetryIsSentOnceAndRecordsWhoAskedForIt() throws Exception {
        // A transient failure whose retry request never reached n8n: the rules allow a retry.
        when(aiAnalysis.analyze(any())).thenReturn(TRANSIENT);
        doThrow(new IllegalArgumentException("Connection refused")).when(n8n).send(any());
        orchestrator.handleWorkflowFailure(event("net-1", "ETIMEDOUT"));
        long id = repository.findByExecutionId("net-1").orElseThrow().getId();
        reset(n8n);

        mvc.perform(get("/api/incidents/{id}/retry-check", id))
                .andExpect(jsonPath("$.allowed").value(true))
                .andExpect(jsonPath("$.status").value("NOTIFY_FAILED"))
                .andExpect(jsonPath("$.maxRetries").value(3));

        mvc.perform(post("/api/incidents/{id}/retry", id)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"requestedBy\":\"AI investigation\",\"reason\":\"the partner API is back\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("RETRY_REQUESTED"))
                .andExpect(jsonPath("$.action").value("RETRY"))
                .andExpect(jsonPath("$.decisionReason",
                        startsWith("Retry requested by AI investigation (the partner API is back). Rules: Transient timeout")));
        verify(n8n).send(any());

        // A second request while the first is pending is refused, so n8n is not asked twice.
        mvc.perform(post("/api/incidents/{id}/retry", id))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.reason").value("A retry was already requested and is waiting for n8n's result"));
    }

    @Test
    void closedAndUnknownIncidentsCannotBeRetried() throws Exception {
        long id = escalated("closed-1", BAD_CREDENTIALS);
        mvc.perform(post("/api/incidents/{id}/resolve", id)).andExpect(status().isOk());

        mvc.perform(post("/api/incidents/{id}/retry", id))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.reason").value("The incident is already closed (RESOLVED)"));
        mvc.perform(post("/api/incidents/{id}/retry", 999_999)).andExpect(status().isNotFound());
    }

    @Test
    void investigationReturnsTheEnginesAnswerAsIs() throws Exception {
        when(investigations.investigate(anyLong())).thenReturn("{\"answer\":\"Reconnect Gmail\",\"steps\":[]}");

        mvc.perform(post("/api/incidents/{id}/investigate", 7))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.answer").value("Reconnect Gmail"));
    }

    private long escalated(String executionId, AiAnalysis analysis) {
        when(aiAnalysis.analyze(any())).thenReturn(analysis);
        orchestrator.handleWorkflowFailure(event(executionId, "boom"));
        Incident incident = repository.findByExecutionId(executionId).orElseThrow();
        assertThat(incident.getStatus()).isEqualTo(IncidentStatus.ESCALATED);
        reset(n8n); // forget the escalation alert; the tests check what a retry request sends
        return incident.getId();
    }

    private static WorkflowFailureEvent event(String executionId, String error) {
        return new WorkflowFailureEvent("Job Finder", "wf-1", executionId, "HTTP Request", error, null, null)
                .normalized();
    }
}
