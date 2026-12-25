package com.autoopsentry.backend.repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;

import com.autoopsentry.backend.domain.Incident;
import com.autoopsentry.backend.model.RecoveryAction;

public interface IncidentRepository extends JpaRepository<Incident, Long>, JpaSpecificationExecutor<Incident> {

    Optional<Incident> findByExecutionId(String executionId);

    /** Closed incidents whose fix is known: recovered by a retry, or resolved by a person with a note. */
    @Query("select i from Incident i where i.analysisSource is not null and (i.status = com.autoopsentry.backend.model.IncidentStatus.RECOVERED "
            + "or (i.status = com.autoopsentry.backend.model.IncidentStatus.RESOLVED and i.resolutionNote is not null and trim(i.resolutionNote) <> '')) "
            + "order by i.closedAt desc")
    java.util.List<Incident> findKnowledge(org.springframework.data.domain.Pageable pageable);

    /** Automatic retries already requested for the same workflow and node since a moment, other than the given incident. */
    long countByWorkflowAndNodeAndActionAndReceivedAtAfterAndIdNot(
            String workflow, String node, RecoveryAction action, Instant since, Long id);

    long countByReceivedAtAfter(Instant since);

    @Query("select i.status, count(i) from Incident i group by i.status")
    List<Object[]> countGroupedByStatus();

    @Query("select i.severity, count(i) from Incident i where i.severity is not null group by i.severity")
    List<Object[]> countGroupedBySeverity();

    @Query("select i.analysisSource, count(i) from Incident i where i.analysisSource is not null group by i.analysisSource")
    List<Object[]> countGroupedByAnalysisSource();

    @Query("select i.category, count(i) from Incident i where i.category is not null group by i.category")
    List<Object[]> countGroupedByCategory();

    /** Incidents Sentinel tried to fix automatically (RECOVERED ones count even if stored before the flag existed). */
    @Query("select count(i) from Incident i where i.retryAttempted = true "
            + "or i.status = com.autoopsentry.backend.model.IncidentStatus.RECOVERED")
    long countAutoFixAttempts();

    @Query("select i.receivedAt, i.status from Incident i where i.receivedAt >= :since")
    List<Object[]> findReceivedAtAndStatusSince(Instant since);

    @Query("select i.receivedAt, i.closedAt from Incident i "
            + "where i.status = com.autoopsentry.backend.model.IncidentStatus.RECOVERED "
            + "and i.closedAt is not null and i.receivedAt >= :since")
    List<Object[]> findRecoveryTimesSince(Instant since);
}
