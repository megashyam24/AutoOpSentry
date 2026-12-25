package com.autoopsentry.backend.service;

import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.stereotype.Service;

import com.autoopsentry.backend.config.SentinelProperties;

import com.autoopsentry.backend.domain.Incident;
import com.autoopsentry.backend.model.AiAnalysis;
import com.autoopsentry.backend.model.RecoveryAction;
import com.autoopsentry.backend.model.RecoveryDecision;
import com.autoopsentry.backend.model.RetryCheck;
import com.autoopsentry.backend.model.WorkflowFailureEvent;

/**
 * Detect → Diagnose → Decide → Notify. Each step's result is saved before the next one
 * starts, so the incident record always shows how far a failure got.
 */
@Service
public class WorkflowOrchestrator implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(WorkflowOrchestrator.class);

    private final IncidentService incidents;
    private final AiAnalysisService aiAnalysis;
    private final RecoveryPolicy recoveryPolicy;
    private final N8nCallbackService n8n;
    private final Duration retryDelay;
    private final int maxRetries;

    /* Delayed retry requests wait here, so the Kafka consumer is never blocked by the wait. */
    private final ScheduledExecutorService delayedRetries = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "delayed-retry");
        thread.setDaemon(true);
        thread.setContextClassLoader(WorkflowOrchestrator.class.getClassLoader());
        return thread;
    });

    public WorkflowOrchestrator(IncidentService incidents,
                                AiAnalysisService aiAnalysis,
                                RecoveryPolicy recoveryPolicy,
                                N8nCallbackService n8n,
                                SentinelProperties properties) {
        this.incidents = incidents;
        this.aiAnalysis = aiAnalysis;
        this.recoveryPolicy = recoveryPolicy;
        this.n8n = n8n;
        this.maxRetries = properties.recovery().maxRetriesPerWindow();
        this.retryDelay = properties.recovery().retryDelay() == null ? Duration.ZERO : properties.recovery().retryDelay();
    }

    public void handleWorkflowFailure(WorkflowFailureEvent event) {
        Optional<Incident> registered = incidents.register(event);
        if (registered.isEmpty()) {
            log.info("Execution {} was already handled; skipping duplicate", event.executionId());
            return;
        }
        Incident incident = registered.get();
        log.info("Incident {} opened: workflow='{}' node='{}'", incident.getId(), event.workflow(), event.node());
        process(incident.getId());
    }

    /** Runs (or re-runs) analysis, decision and notification for an open incident. */
    public Incident process(long incidentId) {
        Incident incident = incidents.startAnalysis(incidentId);

        AiAnalysis analysis = aiAnalysis.analyze(incident.toEvent());
        RecoveryDecision decision = recoveryPolicy.decide(analysis, incidents.retriesSpent(incident));
        incident = incidents.applyAnalysis(incidentId, analysis, decision);
        log.info("Incident {} analysed by {}: {} / {} -> {} ({})", incidentId, analysis.source(),
                analysis.severity(), analysis.category(), decision.action(), decision.reason());

        if (decision.action() == RecoveryAction.RETRY && retryDelay.isPositive()) {
            // Retrying a temporary failure instantly often hits the same outage; give it a moment.
            log.info("Incident {}: asking n8n to retry in {}s", incidentId, retryDelay.toSeconds());
            delayedRetries.schedule(() -> notifyN8n(incidents.get(incidentId)), retryDelay.toMillis(), TimeUnit.MILLISECONDS);
            return incident;
        }
        return notifyN8n(incident);
    }

    /** What the recovery rules say about retrying this incident now. Changes nothing. */
    public RetryCheck checkRetry(long incidentId) {
        Incident incident = incidents.get(incidentId);
        long spent = incidents.retriesSpent(incident);
        String blocked = switch (incident.getStatus()) {
            case RECOVERED, RESOLVED -> "The incident is already closed (" + incident.getStatus() + ")";
            case RECEIVED, ANALYZING -> "The incident is still being analysed";
            case RETRY_REQUESTED -> "A retry was already requested and is waiting for n8n's result";
            case ESCALATED, NOTIFY_FAILED -> incident.analysis() == null ? "The incident has no diagnosis yet" : null;
        };
        if (blocked != null) {
            return new RetryCheck(incidentId, false, blocked, incident.getStatus(), spent, maxRetries);
        }
        RecoveryDecision decision = recoveryPolicy.decide(incident.analysis(), spent);
        return new RetryCheck(incidentId, decision.action() == RecoveryAction.RETRY, decision.reason(),
                incident.getStatus(), spent, maxRetries);
    }

    /**
     * Asks n8n to retry an escalated incident, for a person or the AI investigation. The same recovery
     * rules as the automatic path apply, checked here on the server: whoever asks cannot skip them.
     *
     * @throws RetryRefusedException if any rule fails
     */
    public synchronized Incident requestRetry(long incidentId, String requestedBy, String why) {
        RetryCheck check = checkRetry(incidentId);
        if (!check.allowed()) {
            log.info("Incident {}: retry requested by {} refused: {}", incidentId, requestedBy, check.reason());
            throw new RetryRefusedException(check);
        }
        String who = requestedBy == null || requestedBy.isBlank() ? "a person" : requestedBy.strip();
        String reason = "Retry requested by " + who
                + (why == null || why.isBlank() ? "" : " (" + why.strip() + ")") + ". Rules: " + check.reason();
        incidents.applyDecision(incidentId, RecoveryDecision.retry(reason));
        log.info("Incident {}: retry requested by {} allowed: {}", incidentId, who, check.reason());
        return notifyN8n(incidents.get(incidentId));
    }

    @Override
    public void destroy() {
        delayedRetries.shutdownNow();
    }

    private Incident notifyN8n(Incident incident) {
        try {
            n8n.send(incident);
            return incidents.markNotified(incident.getId());
        } catch (RuntimeException e) {
            log.error("Could not notify n8n about incident {}: {}", incident.getId(), e.getMessage());
            return incidents.markNotifyFailed(incident.getId(), e.getMessage());
        }
    }
}
