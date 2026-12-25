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
