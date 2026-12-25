package com.autoopsentry.backend.controller;

import java.time.DateTimeException;
import java.time.ZoneId;
import java.time.ZoneOffset;

import java.util.List;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.autoopsentry.backend.domain.Incident;
import com.autoopsentry.backend.model.IncidentStatus;
import com.autoopsentry.backend.model.Severity;
import com.autoopsentry.backend.model.RetryCheck;
import com.autoopsentry.backend.service.IncidentService;
import com.autoopsentry.backend.service.InvestigationService;
import com.autoopsentry.backend.service.WorkflowOrchestrator;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

@RestController
@RequestMapping("/api/incidents")
public class IncidentController {

    public record RecoveryResultRequest(@NotNull Boolean success, @Size(max = 4000) String note) {
    }

    public record ResolveRequest(@Size(max = 4000) String note) {
    }

    /** @param requestedBy who is asking, e.g. "AI investigation"; recorded in the decision reason */
    public record RetryRequest(@Size(max = 100) String requestedBy, @Size(max = 500) String reason) {
    }

    private final IncidentService incidents;
    private final WorkflowOrchestrator orchestrator;
    private final InvestigationService investigations;

    public IncidentController(IncidentService incidents, WorkflowOrchestrator orchestrator,
                              InvestigationService investigations) {
        this.incidents = incidents;
        this.orchestrator = orchestrator;
        this.investigations = investigations;
    }

    @GetMapping
    public PageResponse<IncidentResponse> list(
            @RequestParam(required = false) List<IncidentStatus> status,
            @RequestParam(required = false) Severity severity,
            @RequestParam(required = false) String workflow,
            @RequestParam(required = false) Boolean open,
            @RequestParam(defaultValue = "false") boolean attention,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        PageRequest request = PageRequest.of(Math.max(page, 0), Math.clamp(size, 1, 100),
                Sort.by(Sort.Direction.DESC, "receivedAt"));
        Page<Incident> result = incidents.search(status, severity, workflow, open, attention, request);
        return PageResponse.of(result.map(IncidentResponse::from));
    }

    /** Closed incidents and what fixed them, for the AI engine's retrieval of similar past incidents. */
    @GetMapping("/knowledge")
    public List<KnowledgeEntry> knowledge(@RequestParam(defaultValue = "500") int limit) {
        return incidents.knowledge(limit).stream().map(KnowledgeEntry::from).toList();
    }

    /** @param tz IANA time zone of the viewer (e.g. Asia/Kolkata) for the daily trend; UTC if absent or unknown */
    @GetMapping("/stats")
    public IncidentService.Stats stats(@RequestParam(required = false) String tz) {
        ZoneId zone = ZoneOffset.UTC;
        if (tz != null && !tz.isBlank()) {
            try {
                zone = ZoneId.of(tz);
            } catch (DateTimeException ignored) {
                // unknown zone: keep UTC
            }
        }
        return incidents.stats(zone);
    }

    @GetMapping("/{id}")
    public IncidentResponse get(@PathVariable long id) {
        return IncidentResponse.from(incidents.get(id));
    }

    /** Called by n8n after it retried an execution, to record whether the retry fixed it. */
    @PostMapping("/{id}/recovery-result")
    public IncidentResponse recoveryResult(@PathVariable long id, @Valid @RequestBody RecoveryResultRequest body) {
        return IncidentResponse.from(incidents.recordRecoveryOutcome(id, body.success(), body.note()));
    }

    @PostMapping("/{id}/resolve")
    public IncidentResponse resolve(@PathVariable long id,
                                    @Valid @RequestBody(required = false) ResolveRequest body) {
        return IncidentResponse.from(incidents.resolve(id, body == null ? null : body.note()));
    }

    /** Re-runs analysis and notification, e.g. after n8n or the AI engine was down. */
    @PostMapping("/{id}/reprocess")
    public IncidentResponse reprocess(@PathVariable long id) {
        return IncidentResponse.from(orchestrator.process(id));
    }

    /** Dry run: would the recovery rules allow a retry now, and why. Changes nothing. */
    @GetMapping("/{id}/retry-check")
    public RetryCheck retryCheck(@PathVariable long id) {
        return orchestrator.checkRetry(id);
    }

    /**
     * Asks n8n to retry an escalated incident. The recovery rules are checked again here; if any fails
     * the answer is 409 with the reason, and nothing is sent.
     */
    @PostMapping("/{id}/retry")
    public IncidentResponse retry(@PathVariable long id, @Valid @RequestBody(required = false) RetryRequest body) {
        return IncidentResponse.from(orchestrator.requestRetry(id,
                body == null ? null : body.requestedBy(), body == null ? null : body.reason()));
    }

    /** Runs the AI investigation agent on this incident and returns its answer with every tool call. */
    @PostMapping(value = "/{id}/investigate", produces = MediaType.APPLICATION_JSON_VALUE)
    public String investigate(@PathVariable long id) {
        return investigations.investigate(id);
    }
}
