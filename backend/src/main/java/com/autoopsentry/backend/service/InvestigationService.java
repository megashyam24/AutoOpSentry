package com.autoopsentry.backend.service;


import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * Starts the AI engine's investigation agent for one incident. A person starts it from the dashboard;
 * the agent reads incidents through this backend's API and can only retry through
 * {@code POST /api/incidents/{id}/retry}, which applies the recovery rules again.
 */
@Service
public class InvestigationService {

    private static final Logger log = LoggerFactory.getLogger(InvestigationService.class);

    private final RestClient restClient;
    private final IncidentService incidents;

    public InvestigationService(@Qualifier("aiEngineRestClient") RestClient restClient, IncidentService incidents) {
        this.restClient = restClient;
        this.incidents = incidents;
    }

    /** @return the engine's JSON answer: the agent's conclusion and every tool call it made */
    public String investigate(long incidentId) {
        incidents.get(incidentId); // 404 for an unknown incident, before calling the engine
        try {
            return restClient.post()
                    .uri("/investigate")
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .body("{\"incidentId\":" + incidentId + "}")
                    .retrieve()
                    .body(String.class);
        } catch (RestClientException e) {
            log.warn("Investigation of incident {} failed: {}", incidentId, e.getMessage());
            throw new InvestigationUnavailableException(e);
        }
    }

    public static class InvestigationUnavailableException extends RuntimeException {
        InvestigationUnavailableException(Throwable cause) {
            super("The AI investigation is unavailable right now: " + cause.getMessage(), cause);
        }
    }
}
