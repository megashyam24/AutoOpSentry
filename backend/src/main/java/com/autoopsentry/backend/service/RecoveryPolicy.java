package com.autoopsentry.backend.service;

import java.util.Locale;

import org.springframework.stereotype.Component;

import com.autoopsentry.backend.config.SentinelProperties;
import com.autoopsentry.backend.model.AiAnalysis;
import com.autoopsentry.backend.model.RecoveryDecision;
import com.autoopsentry.backend.model.Severity;

/**
 * Decides whether a failure may be retried automatically. Retry is the exception:
 * every guard must pass, otherwise a person is alerted.
 */
@Component
public class RecoveryPolicy {

    private final SentinelProperties.Recovery settings;

    public RecoveryPolicy(SentinelProperties properties) {
        this.settings = properties.recovery();
    }

    /**
     * @param retriesAlreadySpent automatic retries already requested for the same workflow
     *                            and node within the configured window
     */
    public RecoveryDecision decide(AiAnalysis analysis, long retriesAlreadySpent) {
        if (analysis.severity() == Severity.CRITICAL) {
            return RecoveryDecision.escalate("Critical severity always needs a person");
        }
        if (!analysis.category().isTransient()) {
            String label = label(analysis);
            return RecoveryDecision.escalate(Character.toUpperCase(label.charAt(0)) + label.substring(1)
                    + " failures do not fix themselves on retry");
        }
        if (!analysis.recoverable()) {
            return RecoveryDecision.escalate("The analysis judged it not safely recoverable");
        }
        if (analysis.confidence() < settings.minConfidence()) {
            return RecoveryDecision.escalate(String.format(Locale.ROOT,
                    "Confidence %.2f is below the %.2f required to retry automatically",
                    analysis.confidence(), settings.minConfidence()));
        }
        if (retriesAlreadySpent >= settings.maxRetriesPerWindow()) {
            return RecoveryDecision.escalate(String.format(Locale.ROOT,
                    "Retry budget used up: %d automatic retries for this node in the last %s",
                    retriesAlreadySpent, human(settings.window())));
        }
        return RecoveryDecision.retry(String.format(Locale.ROOT,
                "Transient %s failure (confidence %.2f); retry %d of %d in this window",
                label(analysis), analysis.confidence(), retriesAlreadySpent + 1, settings.maxRetriesPerWindow()));
    }

    private static String label(AiAnalysis analysis) {
        return analysis.category().name().toLowerCase(Locale.ROOT).replace('_', ' ');
    }

    private static String human(java.time.Duration duration) {
        if (duration.toMinutes() % 60 == 0) {
            return duration.toHours() + "h";
        }
        return duration.toMinutes() + " min";
    }
}
