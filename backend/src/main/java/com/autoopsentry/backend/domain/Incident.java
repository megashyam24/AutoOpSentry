package com.autoopsentry.backend.domain;

import java.time.Instant;

import com.autoopsentry.backend.model.AiAnalysis;
import com.autoopsentry.backend.model.AnalysisSource;
import com.autoopsentry.backend.model.FailureCategory;
import com.autoopsentry.backend.model.IncidentStatus;
import com.autoopsentry.backend.model.RecoveryAction;
import com.autoopsentry.backend.model.RecoveryDecision;
import com.autoopsentry.backend.model.Severity;
import com.autoopsentry.backend.model.WorkflowFailureEvent;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

@Entity
@Table(name = "incidents", indexes = {
        @Index(name = "idx_incident_status", columnList = "status"),
        @Index(name = "idx_incident_received", columnList = "receivedAt"),
        @Index(name = "idx_incident_workflow_node", columnList = "workflow, node")
})
public class Incident {

    static final int MAX_ERROR_LENGTH = 20_000;
    static final int MAX_TEXT_LENGTH = 4_000;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Version
    private long version;

    @Column(nullable = false, unique = true)
    private String executionId;

    @Column(nullable = false)
    private String workflow;

    private String workflowId;

    @Column(nullable = false)
    private String node;

    @Column(nullable = false, length = MAX_ERROR_LENGTH)
    private String error;

    @Column(length = 2048)
    private String executionUrl;

    private Instant occurredAt;

    @Column(nullable = false)
    private Instant receivedAt;

    @Column(nullable = false)
    private Instant updatedAt;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private IncidentStatus status;

    // Analysis
    @Enumerated(EnumType.STRING)
    @Column(length = 16)
    private Severity severity;

    @Enumerated(EnumType.STRING)
    @Column(length = 32)
    private FailureCategory category;

    @Column(length = MAX_TEXT_LENGTH)
    private String rootCause;

    @Column(length = MAX_TEXT_LENGTH)
    private String recommendation;

    private Boolean recoverable;

    private Double confidence;

    /* Comma-separated ids of the past incidents the AI drew on (RAG context). */
    @Column(length = 255)
    private String similarIncidentIds;

    @Enumerated(EnumType.STRING)
    @Column(length = 16)
    private AnalysisSource analysisSource;

    // Decision and outcome
    @Enumerated(EnumType.STRING)
    @Column(length = 16)
    private RecoveryAction action;

    @Column(length = 1024)
    private String decisionReason;

    private Instant notifiedAt;

    /** True once n8n was asked to retry this failure automatically (kept even if the retry then failed). */
    private Boolean retryAttempted;

    @Column(length = 1024)
    private String notifyError;

    private Instant closedAt;

    @Column(length = MAX_TEXT_LENGTH)
    private String resolutionNote;

    protected Incident() {
        // for JPA
    }

    public static Incident from(WorkflowFailureEvent event) {
        Incident incident = new Incident();
        incident.executionId = event.executionId();
        incident.workflow = event.workflow();
        incident.workflowId = event.workflowId();
        incident.node = event.node();
        incident.error = truncate(event.error(), MAX_ERROR_LENGTH);
        incident.executionUrl = event.executionUrl();
        incident.occurredAt = event.occurredAt();
        incident.receivedAt = Instant.now();
        incident.updatedAt = incident.receivedAt;
        incident.status = IncidentStatus.RECEIVED;
        return incident;
    }

    public WorkflowFailureEvent toEvent() {
        return new WorkflowFailureEvent(workflow, workflowId, executionId, node, error, executionUrl, occurredAt);
    }

    public void startAnalysis() {
        status = IncidentStatus.ANALYZING;
        notifyError = null;
    }

    public void applyAnalysis(AiAnalysis analysis, RecoveryDecision decision) {
        severity = analysis.severity();
        category = analysis.category();
        rootCause = truncate(analysis.rootCause(), MAX_TEXT_LENGTH);
        recommendation = truncate(analysis.recommendation(), MAX_TEXT_LENGTH);
        recoverable = analysis.recoverable();
        confidence = analysis.confidence();
        analysisSource = analysis.source();
        similarIncidentIds = analysis.similarIncidentIds().isEmpty() ? null
                : String.join(",", analysis.similarIncidentIds().stream().map(String::valueOf).toList());
        action = decision.action();
        decisionReason = truncate(decision.reason(), 1024);
    }

    public void applyDecision(RecoveryDecision decision) {
        action = decision.action();
        decisionReason = truncate(decision.reason(), 1024);
    }

    public AiAnalysis analysis() {
        if (analysisSource == null) {
            return null;
        }
        return new AiAnalysis(rootCause, severity, category, recommendation,
                Boolean.TRUE.equals(recoverable), confidence == null ? 0.0 : confidence, analysisSource,
                getSimilarIncidentIds());
    }

    public java.util.List<Long> getSimilarIncidentIds() {
        if (similarIncidentIds == null || similarIncidentIds.isBlank()) {
            return java.util.List.of();
        }
        return java.util.Arrays.stream(similarIncidentIds.split(",")).map(String::strip)
                .filter(s -> !s.isEmpty()).map(Long::valueOf).toList();
    }

    public void markNotified() {
        notifiedAt = Instant.now();
        notifyError = null;
        if (action == RecoveryAction.RETRY) {
            retryAttempted = true;
            status = IncidentStatus.RETRY_REQUESTED;
        } else {
            status = IncidentStatus.ESCALATED;
        }
    }

    public void markNotifyFailed(String reason) {
        notifyError = truncate(reason, 1024);
        status = IncidentStatus.NOTIFY_FAILED;
    }

    public void recordRecoveryOutcome(boolean succeeded, String note) {
        if (succeeded) {
            status = IncidentStatus.RECOVERED;
            closedAt = Instant.now();
        } else {
            status = IncidentStatus.ESCALATED;
            action = RecoveryAction.ESCALATE;
            decisionReason = "Automatic retry did not fix the failure";
        }
        if (note != null && !note.isBlank()) {
            resolutionNote = truncate(note, MAX_TEXT_LENGTH);
        }
    }

    public void resolve(String note) {
        status = IncidentStatus.RESOLVED;
        closedAt = Instant.now();
        if (note != null && !note.isBlank()) {
            resolutionNote = truncate(note, MAX_TEXT_LENGTH);
        }
    }

    @PreUpdate
    void touch() {
        updatedAt = Instant.now();
    }

    private static String truncate(String value, int max) {
        if (value == null || value.length() <= max) {
            return value;
        }
        return value.substring(0, max - 1) + "…";
    }

    public Long getId() { return id; }
    public String getExecutionId() { return executionId; }
    public String getWorkflow() { return workflow; }
    public String getWorkflowId() { return workflowId; }
    public String getNode() { return node; }
    public String getError() { return error; }
    public String getExecutionUrl() { return executionUrl; }
    public Instant getOccurredAt() { return occurredAt; }
    public Instant getReceivedAt() { return receivedAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public IncidentStatus getStatus() { return status; }
    public Severity getSeverity() { return severity; }
    public FailureCategory getCategory() { return category; }
    public String getRootCause() { return rootCause; }
    public String getRecommendation() { return recommendation; }
    public Boolean getRecoverable() { return recoverable; }
    public Double getConfidence() { return confidence; }
    public AnalysisSource getAnalysisSource() { return analysisSource; }
    public RecoveryAction getAction() { return action; }
    public String getDecisionReason() { return decisionReason; }
    public Instant getNotifiedAt() { return notifiedAt; }
    public boolean isRetryAttempted() { return Boolean.TRUE.equals(retryAttempted); }
    public String getNotifyError() { return notifyError; }
    public Instant getClosedAt() { return closedAt; }
    public String getResolutionNote() { return resolutionNote; }
}
