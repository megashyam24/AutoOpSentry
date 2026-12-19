package com.autoopsentry.backend.service;

import java.util.List;
import java.util.regex.Pattern;

import org.springframework.stereotype.Component;

import com.autoopsentry.backend.model.AiAnalysis;
import com.autoopsentry.backend.model.AnalysisSource;
import com.autoopsentry.backend.model.FailureCategory;
import com.autoopsentry.backend.model.Severity;
import com.autoopsentry.backend.model.WorkflowFailureEvent;

/**
 * Deterministic fallback used when the AI engine cannot be reached, so every failure still
 * gets classified and routed. Rules are checked in order; the first match wins.
 */
@Component
public class RuleBasedAnalyzer {

    private record Rule(FailureCategory category, Severity severity, double confidence,
                        Pattern pattern, String rootCause, String recommendation) {
    }

    private static Rule rule(FailureCategory category, Severity severity, double confidence,
                             String regex, String rootCause, String recommendation) {
        return new Rule(category, severity, confidence,
                Pattern.compile(regex, Pattern.CASE_INSENSITIVE), rootCause, recommendation);
    }

    private static final List<Rule> RULES = List.of(
            rule(FailureCategory.RATE_LIMIT, Severity.MEDIUM, 0.8,
                    "\\b429\\b|rate.?limit|too many requests|quota exceeded|resource.?exhausted",
                    "The upstream API is rate limiting requests.",
                    "Retry after a delay; consider adding a Wait node or lowering batch sizes."),
            rule(FailureCategory.TIMEOUT, Severity.MEDIUM, 0.8,
                    "timed? ?out|timeout|ETIMEDOUT|ESOCKETTIMEDOUT|deadline exceeded",
                    "The request did not complete in time.",
                    "Retry the execution; if it keeps happening, raise the node timeout or check the service's latency."),
            rule(FailureCategory.NETWORK, Severity.HIGH, 0.75,
                    "ECONNREFUSED|ECONNRESET|ENOTFOUND|EAI_AGAIN|EHOSTUNREACH|socket hang up|network error|getaddrinfo",
                    "A network connection to the target service failed.",
                    "Retry the execution; if it persists, check that the service is up and reachable from n8n."),
            rule(FailureCategory.EXTERNAL_SERVICE, Severity.HIGH, 0.75,
                    "\\b50[0234]\\b|bad gateway|service unavailable|gateway timeout|internal server error",
                    "The external service returned a server error.",
                    "Retry later; check the provider's status page if it continues."),
            rule(FailureCategory.AUTHENTICATION, Severity.HIGH, 0.8,
                    "\\b401\\b|unauthori[sz]ed|invalid (api )?key|invalid credentials|invalid_grant|token (has )?expired|authentication failed",
                    "The credentials used by the node were rejected.",
                    "Re-authenticate or rotate the credential in n8n, then re-run the execution."),
            rule(FailureCategory.PERMISSION, Severity.HIGH, 0.8,
                    "\\b403\\b|forbidden|permission denied|access denied|insufficient (permissions|scope)",
                    "The credential lacks permission for this operation.",
                    "Grant the missing scope or permission to the account used by the node."),
            rule(FailureCategory.NOT_FOUND, Severity.MEDIUM, 0.7,
                    "\\b404\\b|not found|does not exist|no such",
                    "A resource the workflow references does not exist.",
                    "Check IDs, URLs and paths referenced by the node; the resource may have been deleted or renamed."),
            rule(FailureCategory.CODE, Severity.HIGH, 0.75,
                    "TypeError|ReferenceError|SyntaxError|is not a function|is not defined|cannot read propert",
                    "A Code or expression node threw an error.",
                    "Fix the expression or code; check for missing fields in the incoming data."),
            rule(FailureCategory.VALIDATION, Severity.MEDIUM, 0.65,
                    "\\b400\\b|\\b422\\b|bad request|invalid|validation|is required|missing (required )?(field|parameter)",
                    "The request sent by the node was rejected as invalid.",
                    "Inspect the data the node sends; a field may be missing or have the wrong format."),
            rule(FailureCategory.CONFIGURATION, Severity.MEDIUM, 0.6,
                    "credential|not configured|misconfigur",
                    "The node is missing configuration or credentials.",
                    "Open the node in n8n and complete its configuration.")
    );

    public AiAnalysis analyze(WorkflowFailureEvent event) {
        String error = event.error() == null ? "" : event.error();
        for (Rule rule : RULES) {
            if (rule.pattern().matcher(error).find()) {
                return new AiAnalysis(
                        rule.rootCause(),
                        rule.severity(),
                        rule.category(),
                        rule.recommendation(),
                        rule.category().isTransient(),
                        rule.confidence(),
                        AnalysisSource.RULES);
            }
        }
        return new AiAnalysis(
                "The failure did not match a known pattern.",
                Severity.MEDIUM,
                FailureCategory.UNKNOWN,
                "Open the execution in n8n and inspect node \"" + event.node() + "\".",
                false,
                0.3,
                AnalysisSource.RULES);
    }
}
