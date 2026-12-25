package com.autoopsentry.backend.service;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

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
import com.autoopsentry.backend.model.FailureCategory;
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
            /* Open incidents a person has to act on: escalated, not delivered to n8n, or a retry with no result. */
            long needsAttention,
            /* Of those, automatic retries n8n never reported a result for. */
            long retriesUnconfirmed,
            Map<IncidentStatus, Long> byStatus,
            Map<Severity, Long> bySeverity,
            Map<AnalysisSource, Long> byAnalysisSource,
            Map<FailureCategory, Long> byCategory,
            AutoFix autoFix,
            List<DayTrend> trend) {
    }

    /**
     * @param attempted          failures Sentinel tried to fix by retrying
     * @param recovered          of those, how many the retry fixed
     * @param successRate        recovered / attempted, or null before the first attempt
     * @param avgRecoverySeconds mean time from detection to recovery over the last 30 days, or null
     */
    public record AutoFix(long attempted, long recovered, Double successRate, Long avgRecoverySeconds) {
    }

    /** Failures received on one day, by outcome. */
    public record DayTrend(LocalDate date, long autoFixed, long neededPerson, long inProgress) {
    }

    static final int TREND_DAYS = 14;

    /** A retry without a result from n8n after this long needs a person to check it. */
    public static final Duration RETRY_RESULT_TIMEOUT = Duration.ofMinutes(10);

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

    /** Replaces the recovery decision, keeping the diagnosis. */
    @Transactional
    public Incident applyDecision(long id, RecoveryDecision decision) {
        Incident incident = get(id);
        requireOpen(incident);
        incident.applyDecision(decision);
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
    public Page<Incident> search(Collection<IncidentStatus> statuses, Severity severity, String workflow, Boolean open,
                                 boolean attention, Pageable pageable) {
        List<Specification<Incident>> filters = new ArrayList<>();
        if (statuses != null && !statuses.isEmpty()) {
            filters.add((root, query, cb) -> root.get("status").in(statuses));
        }
        if (attention) {
            filters.add(needsAttention(Instant.now()));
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

    /** Escalated, not delivered to n8n, or a retry that never reported a result. */
    static Specification<Incident> needsAttention(Instant now) {
        Specification<Incident> handedToPerson = (root, query, cb) ->
                root.get("status").in(IncidentStatus.ESCALATED, IncidentStatus.NOTIFY_FAILED);
        return handedToPerson.or(retryUnconfirmed(now));
    }

    static Specification<Incident> retryUnconfirmed(Instant now) {
        Instant cutoff = now.minus(RETRY_RESULT_TIMEOUT);
        return (root, query, cb) -> cb.and(
                cb.equal(root.get("status"), IncidentStatus.RETRY_REQUESTED),
                cb.or(
                        cb.and(cb.isNotNull(root.get("notifiedAt")), cb.lessThan(root.get("notifiedAt"), cutoff)),
                        cb.and(cb.isNull(root.get("notifiedAt")), cb.lessThan(root.get("updatedAt"), cutoff))));
    }

    /** Closed incidents with a known fix, newest first: what the AI engine retrieves from (RAG). */
    @Transactional(readOnly = true)
    public List<Incident> knowledge(int limit) {
        return repository.findKnowledge(org.springframework.data.domain.PageRequest.of(0, Math.clamp(limit, 1, 1000)));
    }

    @Transactional(readOnly = true)
    public Stats stats() {
        return stats(ZoneOffset.UTC);
    }

    /** @param zone the viewer's time zone, so trend days line up with their calendar */
    @Transactional(readOnly = true)
    public Stats stats(ZoneId zone) {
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
        long retriesUnconfirmed = repository.count(retryUnconfirmed(Instant.now()));
        long needsAttention = byStatus.get(IncidentStatus.ESCALATED) + byStatus.get(IncidentStatus.NOTIFY_FAILED)
                + retriesUnconfirmed;

        Map<FailureCategory, Long> byCategory = new EnumMap<>(FailureCategory.class);
        repository.countGroupedByCategory().forEach(row -> byCategory.put((FailureCategory) row[0], (Long) row[1]));

        return new Stats(total, open, last24h, needsAttention, retriesUnconfirmed, byStatus, bySeverity, bySource, byCategory,
                autoFix(byStatus.get(IncidentStatus.RECOVERED)), trend(zone));
    }

    private AutoFix autoFix(long recovered) {
        long attempted = repository.countAutoFixAttempts();
        Double rate = attempted == 0 ? null : (double) recovered / attempted;
        List<Object[]> times = repository.findRecoveryTimesSince(Instant.now().minus(30, ChronoUnit.DAYS));
        Long avgSeconds = times.isEmpty() ? null : Math.round(times.stream()
                .mapToLong(row -> Duration.between((Instant) row[0], (Instant) row[1]).toSeconds())
                .average()
                .orElse(0));
        return new AutoFix(attempted, recovered, rate, avgSeconds);
    }

    private List<DayTrend> trend(ZoneId zone) {
        LocalDate today = LocalDate.now(zone);
        LocalDate first = today.minusDays(TREND_DAYS - 1L);
        Map<LocalDate, long[]> days = new TreeMap<>();
        for (LocalDate d = first; !d.isAfter(today); d = d.plusDays(1)) {
            days.put(d, new long[3]);
        }
        Instant since = first.atStartOfDay(zone).toInstant();
        for (Object[] row : repository.findReceivedAtAndStatusSince(since)) {
            long[] counts = days.get(LocalDate.ofInstant((Instant) row[0], zone));
            if (counts == null) {
                continue;
            }
            switch ((IncidentStatus) row[1]) {
                case RECOVERED -> counts[0]++;
                case ESCALATED, RESOLVED, NOTIFY_FAILED -> counts[1]++;
                default -> counts[2]++;
            }
        }
        List<DayTrend> trend = new ArrayList<>();
        days.forEach((date, c) -> trend.add(new DayTrend(date, c[0], c[1], c[2])));
        return trend;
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
