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
}
