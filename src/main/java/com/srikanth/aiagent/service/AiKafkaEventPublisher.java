package com.srikanth.aiagent.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Publishes sanitized AI lifecycle events to Kafka (IDs, statuses, and checksums only — never secrets or PII).
 */
@Service
public class AiKafkaEventPublisher {

    private static final Logger log = LoggerFactory.getLogger(AiKafkaEventPublisher.class);

    private final KafkaTemplate<String, Object> kafkaTemplate;
    private final boolean kafkaEnabled;
    private final String topicPrefix;

    public AiKafkaEventPublisher(
            @Autowired(required = false) KafkaTemplate<String, Object> kafkaTemplate,
            @Value("${app.kafka.enabled:false}") boolean kafkaEnabled,
            @Value("${app.kafka.topics.ai-prefix:ticket.ai}") String topicPrefix) {
        this.kafkaTemplate = kafkaTemplate;
        this.kafkaEnabled = kafkaEnabled;
        this.topicPrefix = topicPrefix;
    }

    public void publish(String eventSuffix, Long ticketId, Long runId, String status, String checksum) {
        if (!kafkaEnabled || kafkaTemplate == null) {
            return;
        }
        String topic = topicPrefix + "." + eventSuffix;
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("ticketId", ticketId);
        payload.put("aiRunId", runId);
        payload.put("status", status);
        if (checksum != null && !checksum.isBlank()) {
            payload.put("checksum", checksum);
        }
        payload.put("timestamp", Instant.now().toString());
        try {
            kafkaTemplate.send(topic, String.valueOf(ticketId), payload);
        } catch (Exception ex) {
            log.warn("Non-blocking Kafka publish failed for topic={}: {}", topic, ex.getMessage());
        }
    }
}
