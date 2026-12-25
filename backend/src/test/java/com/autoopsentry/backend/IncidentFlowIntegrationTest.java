package com.autoopsentry.backend;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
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
import com.autoopsentry.backend.model.RecoveryAction;
import com.autoopsentry.backend.model.Severity;
import com.autoopsentry.backend.model.WorkflowFailureEvent;
import com.autoopsentry.backend.repository.IncidentRepository;
import com.autoopsentry.backend.service.AiAnalysisService;
import com.autoopsentry.backend.service.EventPublishException;
import com.autoopsentry.backend.service.KafkaProducerService;
import com.autoopsentry.backend.service.N8nCallbackService;
import com.autoopsentry.backend.service.WorkflowOrchestrator;

/**
 * Runs the real orchestrator, policy, persistence and REST layer against an in-memory database.
 * Only the external systems (Kafka, AI engine, n8n) are replaced.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class IncidentFlowIntegrationTest {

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

    private static final AiAnalysis TRANSIENT = new AiAnalysis(
            "Upstream timed out", Severity.MEDIUM, FailureCategory.TIMEOUT, "Retry", true, 0.9, AnalysisSource.AI);

    private static final AiAnalysis BAD_CREDENTIALS = new AiAnalysis(
            "Token expired", Severity.HIGH, FailureCategory.AUTHENTICATION, "Reconnect", false, 0.95, AnalysisSource.AI);

    @BeforeEach
    void clean() {
        repository.deleteAll();
    }

    @Test
    void webhookPublishesValidEventAndRejectsInvalidOne() throws Exception {
        mvc.perform(post("/api/events/workflow-failed")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"workflow":"Job Finder","executionId":"42","node":"Gmail","error":"boom","extra":"ignored"}
                                """))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.executionId").value("42"));
        verify(producer).publish(any());

        mvc.perform(post("/api/events/workflow-failed")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"executionId\":\"43\"}"))
                .andExpect(status().isBadRequest());
        verify(producer, times(1)).publish(any());
    }

    @Test
    void webhookAnswers503WhenKafkaIsDown() throws Exception {
        doThrow(new EventPublishException("down", null)).when(producer).publish(any());

        mvc.perform(post("/api/events/workflow-failed")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"workflow\":\"wf\",\"error\":\"boom\"}"))
                .andExpect(status().isServiceUnavailable());
    }

    @Test
    void transientFailureIsRetriedAndRecoveryClosesIt() throws Exception {
        when(aiAnalysis.analyze(any())).thenReturn(TRANSIENT);

        orchestrator.handleWorkflowFailure(event("exec-1", "ETIMEDOUT"));

        Incident incident = repository.findByExecutionId("exec-1").orElseThrow();
        assertThat(incident.getStatus()).isEqualTo(IncidentStatus.RETRY_REQUESTED);
        assertThat(incident.getAction()).isEqualTo(RecoveryAction.RETRY);
        verify(n8n).send(any());

        mvc.perform(post("/api/incidents/{id}/recovery-result", incident.getId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"success\":true,\"note\":\"second run passed\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("RECOVERED"))
                .andExpect(jsonPath("$.retryAttempted").value(true))
                .andExpect(jsonPath("$.resolutionNote").value("second run passed"));

        // The dashboard's auto-fix numbers and trend reflect it
        mvc.perform(get("/api/incidents/stats").param("tz", "Asia/Kolkata"))
                .andExpect(jsonPath("$.autoFix.attempted").value(1))
                .andExpect(jsonPath("$.autoFix.recovered").value(1))
                .andExpect(jsonPath("$.autoFix.successRate").value(1.0))
                .andExpect(jsonPath("$.autoFix.avgRecoverySeconds").isNumber())
                .andExpect(jsonPath("$.needsAttention").value(0))
                .andExpect(jsonPath("$.byCategory.TIMEOUT").value(1))
                .andExpect(jsonPath("$.trend.length()").value(14))
                .andExpect(jsonPath("$.trend[13].autoFixed").value(1));

        // A closed incident cannot be reopened by a late callback
        mvc.perform(post("/api/incidents/{id}/recovery-result", incident.getId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"success\":false}"))
                .andExpect(status().isConflict());
    }

    @Test
    void nonRecoverableFailureIsEscalated() {
        when(aiAnalysis.analyze(any())).thenReturn(BAD_CREDENTIALS);

        orchestrator.handleWorkflowFailure(event("exec-2", "401"));

        Incident incident = repository.findByExecutionId("exec-2").orElseThrow();
        assertThat(incident.getStatus()).isEqualTo(IncidentStatus.ESCALATED);
        assertThat(incident.getSeverity()).isEqualTo(Severity.HIGH);
    }

    @Test
    void duplicateDeliveryIsProcessedOnce() {
        when(aiAnalysis.analyze(any())).thenReturn(TRANSIENT);

        orchestrator.handleWorkflowFailure(event("exec-3", "timeout"));
        orchestrator.handleWorkflowFailure(event("exec-3", "timeout"));

        assertThat(repository.count()).isEqualTo(1);
        verify(n8n, times(1)).send(any());
    }

    @Test
    void retryBudgetStopsRetryLoops() {
        when(aiAnalysis.analyze(any())).thenReturn(TRANSIENT);

        for (int i = 1; i <= 4; i++) {
            orchestrator.handleWorkflowFailure(event("loop-" + i, "timeout"));
        }

        assertThat(repository.findByExecutionId("loop-3").orElseThrow().getAction()).isEqualTo(RecoveryAction.RETRY);
        Incident fourth = repository.findByExecutionId("loop-4").orElseThrow();
        assertThat(fourth.getAction()).isEqualTo(RecoveryAction.ESCALATE);
        assertThat(fourth.getDecisionReason()).contains("Retry budget");
    }

    @Test
    void unreachableN8nIsRecordedAndCanBeReprocessed() throws Exception {
        when(aiAnalysis.analyze(any())).thenReturn(BAD_CREDENTIALS);
        doThrow(new IllegalArgumentException("Connection refused")).when(n8n).send(any());

        orchestrator.handleWorkflowFailure(event("exec-4", "401"));

        Incident incident = repository.findByExecutionId("exec-4").orElseThrow();
        assertThat(incident.getStatus()).isEqualTo(IncidentStatus.NOTIFY_FAILED);
        assertThat(incident.getNotifyError()).contains("Connection refused");

        org.mockito.Mockito.reset(n8n);
        mvc.perform(post("/api/incidents/{id}/reprocess", incident.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ESCALATED"))
                .andExpect(jsonPath("$.notifyError").doesNotExist());
    }

    @Autowired
    org.springframework.jdbc.core.JdbcTemplate jdbc;

    @Test
    void unansweredRetryNeedsAttentionAfterTimeout() throws Exception {
        when(aiAnalysis.analyze(any())).thenReturn(TRANSIENT, TRANSIENT, BAD_CREDENTIALS);
        orchestrator.handleWorkflowFailure(event("fresh-retry", "timeout"));
        orchestrator.handleWorkflowFailure(event("stale-retry", "timeout"));
        orchestrator.handleWorkflowFailure(event("escalated", "401"));

        // n8n accepted the retry 11 minutes ago and never reported a result
        jdbc.update("update incidents set notified_at = ? where execution_id = ?",
                java.sql.Timestamp.from(java.time.Instant.now().minus(java.time.Duration.ofMinutes(11))), "stale-retry");

        mvc.perform(get("/api/incidents/stats"))
                .andExpect(jsonPath("$.needsAttention").value(2))
                .andExpect(jsonPath("$.retriesUnconfirmed").value(1));

        mvc.perform(get("/api/incidents").param("attention", "true"))
                .andExpect(jsonPath("$.totalElements").value(2))
                .andExpect(jsonPath("$.content[*].executionId",
                        org.hamcrest.Matchers.containsInAnyOrder("stale-retry", "escalated")));

        mvc.perform(get("/api/incidents").param("status", "ESCALATED,NOTIFY_FAILED"))
                .andExpect(jsonPath("$.totalElements").value(1));
    }

    @Test
    void knowledgeHoldsOnlyClosedIncidentsWithAKnownFixAndSimilarIdsAreStored() throws Exception {
        AiAnalysis withContext = new AiAnalysis("Upstream timed out", Severity.MEDIUM, FailureCategory.TIMEOUT,
                "Retry", true, 0.9, AnalysisSource.AI, java.util.List.of(3L, 1L));
        when(aiAnalysis.analyze(any())).thenReturn(withContext, BAD_CREDENTIALS, BAD_CREDENTIALS, BAD_CREDENTIALS);
        orchestrator.handleWorkflowFailure(event("recovered", "timeout"));
        orchestrator.handleWorkflowFailure(event("resolved-with-note", "401"));
        orchestrator.handleWorkflowFailure(event("resolved-without-note", "401"));
        orchestrator.handleWorkflowFailure(event("still-open", "401"));
        long recovered = repository.findByExecutionId("recovered").orElseThrow().getId();
        long withNote = repository.findByExecutionId("resolved-with-note").orElseThrow().getId();
        long withoutNote = repository.findByExecutionId("resolved-without-note").orElseThrow().getId();

        mvc.perform(post("/api/incidents/{id}/recovery-result", recovered)
                .contentType(MediaType.APPLICATION_JSON).content("{\"success\":true}"));
        mvc.perform(post("/api/incidents/{id}/resolve", withNote)
                .contentType(MediaType.APPLICATION_JSON).content("{\"note\":\"Reconnected the Gmail credential\"}"));
        mvc.perform(post("/api/incidents/{id}/resolve", withoutNote)
                .contentType(MediaType.APPLICATION_JSON).content("{}"));

        mvc.perform(get("/api/incidents/knowledge"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[*].id", org.hamcrest.Matchers.containsInAnyOrder((int) recovered, (int) withNote)))
                .andExpect(jsonPath("$[?(@.id == " + withNote + ")].fix").value("Resolved by a person: Reconnected the Gmail credential"))
                .andExpect(jsonPath("$[?(@.id == " + recovered + ")].fix",
                        org.hamcrest.Matchers.contains(org.hamcrest.Matchers.startsWith("Re-running the execution automatically fixed it"))));

        // The past incidents the AI drew on are kept with the diagnosis
        mvc.perform(get("/api/incidents/{id}", recovered))
                .andExpect(jsonPath("$.similarIncidentIds", org.hamcrest.Matchers.contains(3, 1)));
    }

    @Test
    void listsFiltersAndCounts() throws Exception {
        when(aiAnalysis.analyze(any())).thenReturn(TRANSIENT, BAD_CREDENTIALS);
        orchestrator.handleWorkflowFailure(event("a", "timeout"));
        orchestrator.handleWorkflowFailure(event("b", "401"));
        long escalatedId = repository.findByExecutionId("b").orElseThrow().getId();

        mvc.perform(get("/api/incidents"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(2))
                .andExpect(jsonPath("$.content[0].executionId").value("b"));

        mvc.perform(get("/api/incidents").param("status", "ESCALATED"))
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].category").value("AUTHENTICATION"));

        mvc.perform(post("/api/incidents/{id}/resolve", escalatedId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"note\":\"rotated token\"}"))
                .andExpect(jsonPath("$.status").value("RESOLVED"));

        mvc.perform(get("/api/incidents").param("open", "true"))
                .andExpect(jsonPath("$.totalElements").value(1));

        mvc.perform(get("/api/incidents/stats"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.open").value(1))
                .andExpect(jsonPath("$.byStatus.RESOLVED").value(1))
                .andExpect(jsonPath("$.bySeverity.MEDIUM").value(1))
                .andExpect(jsonPath("$.autoFix.attempted").value(1))
                .andExpect(jsonPath("$.autoFix.recovered").value(0))
                .andExpect(jsonPath("$.autoFix.successRate").value(0.0))
                .andExpect(jsonPath("$.trend[13].inProgress").value(1))
                .andExpect(jsonPath("$.trend[13].neededPerson").value(1));

        // System status always answers, whether or not Kafka, the AI engine and n8n are running here
        mvc.perform(get("/api/system/status"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.components.length()").value(4))
                .andExpect(jsonPath("$.components[0].state").value("UP"))
                .andExpect(jsonPath("$.overall").isString());

        mvc.perform(get("/api/incidents/{id}", 999_999))
                .andExpect(status().isNotFound());
    }

    private static WorkflowFailureEvent event(String executionId, String error) {
        return new WorkflowFailureEvent("Job Finder", "wf-1", executionId, "HTTP Request", error, null, null)
                .normalized();
    }
}
