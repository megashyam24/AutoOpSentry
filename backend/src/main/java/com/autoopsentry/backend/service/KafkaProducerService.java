package com.autoopsentry.backend.service;

import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.springframework.kafka.KafkaException;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;

import com.autoopsentry.backend.config.SentinelProperties;
import com.autoopsentry.backend.model.WorkflowFailureEvent;

import tools.jackson.databind.json.JsonMapper;

@Service
public class KafkaProducerService {

    private static final long SEND_TIMEOUT_SECONDS = 15;

    private final KafkaTemplate<String, String> kafkaTemplate;
    private final JsonMapper jsonMapper;
    private final String topic;

    public KafkaProducerService(KafkaTemplate<String, String> kafkaTemplate,
                                JsonMapper jsonMapper,
                                SentinelProperties properties) {
        this.kafkaTemplate = kafkaTemplate;
        this.jsonMapper = jsonMapper;
        this.topic = properties.topics().workflowFailed();
    }

    /**
     * Publishes the failure keyed by execution id, so redeliveries of one execution stay in order,
     * and waits for the broker's acknowledgement: callers only hear "accepted" once the event is durable.
     */
    public void publish(WorkflowFailureEvent event) {
        String payload = jsonMapper.writeValueAsString(event);
        try {
            kafkaTemplate.send(topic, event.executionId(), payload).get(SEND_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new EventPublishException("Interrupted while publishing to Kafka", e);
        } catch (ExecutionException | TimeoutException | KafkaException
                 | org.apache.kafka.common.KafkaException e) {
            // KafkaException: send() itself fails fast (max.block.ms) when the broker is unreachable
            throw new EventPublishException("Kafka did not accept the event: " + e.getMessage(), e);
        }
    }
}
