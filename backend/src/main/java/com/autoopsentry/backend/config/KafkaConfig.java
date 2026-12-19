package com.autoopsentry.backend.config;

import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.TopicPartition;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.FixedBackOff;

import com.autoopsentry.backend.service.InvalidEventException;

@Configuration
public class KafkaConfig {

    private static final Logger log = LoggerFactory.getLogger(KafkaConfig.class);

    @Bean
    NewTopic workflowFailedTopic(SentinelProperties properties) {
        return TopicBuilder.name(properties.topics().workflowFailed())
                .partitions(properties.topics().partitions())
                .replicas(1)
                .build();
    }

    @Bean
    NewTopic workflowFailedDeadLetterTopic(SentinelProperties properties) {
        return TopicBuilder.name(properties.topics().deadLetter())
                .partitions(1)
                .replicas(1)
                .build();
    }

    /**
     * Records the listener cannot handle are retried a few times, then parked on the
     * dead-letter topic instead of blocking the partition or being silently dropped.
     * Malformed payloads skip the retries: they will never succeed.
     */
    @Bean
    DefaultErrorHandler kafkaErrorHandler(KafkaTemplate<String, String> template, SentinelProperties properties) {
        String deadLetterTopic = properties.topics().deadLetter();
        DeadLetterPublishingRecoverer recoverer = new DeadLetterPublishingRecoverer(template,
                (record, ex) -> {
                    log.error("Sending record at offset {} of {} to {}: {}",
                            record.offset(), record.topic(), deadLetterTopic, ex.getMessage());
                    return new TopicPartition(deadLetterTopic, 0);
                });
        DefaultErrorHandler handler = new DefaultErrorHandler(recoverer, new FixedBackOff(2_000L, 2));
        handler.addNotRetryableExceptions(InvalidEventException.class);
        return handler;
    }
}
