package com.autoopsentry.backend.service;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.autoopsentry.backend.config.SentinelProperties;
import com.autoopsentry.backend.domain.Incident;
import com.autoopsentry.backend.model.AiAnalysis;
import com.autoopsentry.backend.model.AnalysisSource;
import com.autoopsentry.backend.model.IncidentStatus;
import com.autoopsentry.backend.model.RecoveryAction;
import com.autoopsentry.backend.model.RecoveryDecision;
import com.autoopsentry.backend.model.Severity;
import com.autoopsentry.backend.model.WorkflowFailureEvent;
import com.autoopsentry.backend.repository.IncidentRepository;

@Service
public class IncidentService {

    public record Stats(
            long total,
            long open,
            long last24h,
            Map<IncidentStatus, Long> byStatus,
            Map<Severity, Long> bySeverity,
            Map<AnalysisSource, Long> byAnalysisSource) {
    }

    private static final List<IncidentStatus> CLOSED =
            List.of(IncidentStatus.RECOVERED, IncidentStatus.RESOLVED);

    private final IncidentRepository repository;
    private final SentinelProperties.Recovery recovery;

    public IncidentService(IncidentRepository repository, SentinelProperties properties) {
        this.repository = repository;
        this.recovery = properties.recovery();
    }

    /**
     * Records a failure. Returns empty when this execution was already handled, so Kafka
     * redeliveries and duplicate webhooks do not alert twice. An incident left in RECEIVED
     * (the app stopped mid-way) is returned again so it gets finished.
     */
    @Transactional
    public Optional<Incident> register(WorkflowFailureEvent event) {
        Optional<Incident> existing = repository.findByExecutionId(event.executionId());
        if (existing.isPresent()) {
            return existing.filter(i -> i.getStatus() == IncidentStatus.RECEIVED);
        }
        try {
            return Optional.of(repository.saveAndFlush(Incident.from(event)));
        } catch (DataIntegrityViolationException raceLost) {
            return Optional.empty();
        }
    }

    @Transactional(readOnly = true)
    public Incident get(long id) {
        return repository.findById(id).orElseThrow(() -> new IncidentNotFoundException(id));
    }

    @Transactional
    public Incident startAnalysis(long id) {
        Incident incident = get(id);
        requireOpen(incident);
        incident.startAnalysis();
        return incident;
    }

    @Transactional(readOnly = true)
    public long retriesSpent(Incident incident) {
        Instant since = Instant.now().minus(recovery.window());
        return repository.countByWorkflowAndNodeAndActionAndReceivedAtAfterAndIdNot(
                incident.getWorkflow(), incident.getNode(), RecoveryAction.RETRY, since, incident.getId());
    }

    @Transactional
    public Incident applyAnalysis(long id, AiAnalysis analysis, RecoveryDecision decision) {
        Incident incident = get(id);
        incident.applyAnalysis(analysis, decision);
        return incident;
    }

    @Transactional
    public Incident markNotified(long id) {
        Incident incident = get(id);
        incident.markNotified();
        return incident;
    }

    @Transactional
    public Incident markNotifyFailed(long id, String reason) {
        Incident incident = get(id);
        incident.markNotifyFailed(reason);
        return incident;
    }

    @Transactional
    public Incident recordRecoveryOutcome(long id, boolean succeeded, String note) {
        Incident incident = get(id);
        requireOpen(incident);
        incident.recordRecoveryOutcome(succeeded, note);
        return incident;
    }

    @Transactional
    public Incident resolve(long id, String note) {
        Incident incident = get(id);
        requireOpen(incident);
        incident.resolve(note);
        return incident;
    }

    @Transactional(readOnly = true)
    public Page<Incident> search(IncidentStatus status, Severity severity, String workflow, Boolean open,
                                 Pageable pageable) {
        List<Specification<Incident>> filters = new ArrayList<>();
        if (status != null) {
            filters.add((root, query, cb) -> cb.equal(root.get("status"), status));
        }
        if (severity != null) {
            filters.add((root, query, cb) -> cb.equal(root.get("severity"), severity));
        }
        if (workflow != null && !workflow.isBlank()) {
            String pattern = "%" + workflow.strip().toLowerCase(Locale.ROOT) + "%";
            filters.add((root, query, cb) -> cb.like(cb.lower(root.get("workflow")), pattern));
        }
        if (Boolean.TRUE.equals(open)) {
            filters.add((root, query, cb) -> cb.not(root.get("status").in(CLOSED)));
        } else if (Boolean.FALSE.equals(open)) {
            filters.add((root, query, cb) -> root.get("status").in(CLOSED));
        }
        return repository.findAll(Specification.allOf(filters), pageable);
    }

    @Transactional(readOnly = true)
    public Stats stats() {
        Map<IncidentStatus, Long> byStatus = zeroed(IncidentStatus.class);
        repository.countGroupedByStatus().forEach(row -> byStatus.put((IncidentStatus) row[0], (Long) row[1]));

        Map<Severity, Long> bySeverity = zeroed(Severity.class);
        repository.countGroupedBySeverity().forEach(row -> bySeverity.put((Severity) row[0], (Long) row[1]));

        Map<AnalysisSource, Long> bySource = zeroed(AnalysisSource.class);
        repository.countGroupedByAnalysisSource().forEach(row -> bySource.put((AnalysisSource) row[0], (Long) row[1]));

        long total = byStatus.values().stream().mapToLong(Long::longValue).sum();
        long open = byStatus.entrySet().stream()
                .filter(e -> e.getKey().isOpen())
                .mapToLong(Map.Entry::getValue)
                .sum();
        long last24h = repository.countByReceivedAtAfter(Instant.now().minus(24, ChronoUnit.HOURS));
        return new Stats(total, open, last24h, byStatus, bySeverity, bySource);
    }

    private static void requireOpen(Incident incident) {
        if (!incident.getStatus().isOpen()) {
            throw new IllegalStateException(
                    "Incident " + incident.getId() + " is already closed (" + incident.getStatus() + ")");
        }
    }

    private static <E extends Enum<E>> Map<E, Long> zeroed(Class<E> type) {
        Map<E, Long> map = new EnumMap<>(type);
        for (E value : type.getEnumConstants()) {
            map.put(value, 0L);
        }
        return map;
    }
}
