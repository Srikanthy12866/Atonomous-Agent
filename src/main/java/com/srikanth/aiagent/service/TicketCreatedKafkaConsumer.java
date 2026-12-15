package com.srikanth.aiagent.service;

import com.srikanth.aiagent.dto.AiAgentDtos.StartAiRunRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;

/**
 * Consumes ticket-created Kafka events and triggers idempotent AI triage when AI_AUTO_TRIAGE=true.
 */
@Service
public class TicketCreatedKafkaConsumer {

    private static final Logger log = LoggerFactory.getLogger(TicketCreatedKafkaConsumer.class);

    private final TicketAiOrchestratorService orchestrator;
    private final boolean autoTriageOnCreate;

    public TicketCreatedKafkaConsumer(
            TicketAiOrchestratorService orchestrator,
            @Value("${app.ai.auto-triage-on-create:false}") boolean autoTriageOnCreate) {
        this.orchestrator = orchestrator;
        this.autoTriageOnCreate = autoTriageOnCreate;
    }

    @KafkaListener(
            topics = "${app.kafka.topics.ticket-created:ticket-created-topic}",
            groupId = "${spring.kafka.consumer.group-id:ai-ticket-agent-group}",
            autoStartup = "${app.kafka.enabled:false}"
    )
    public void onTicketCreated(Map<String, Object> event) {
        if (!autoTriageOnCreate || event == null) {
            return;
        }
        try {
            String ticketCode = String.valueOf(event.getOrDefault("ticketCode", ""));
            String title = String.valueOf(event.getOrDefault("title", "Automated Ticket Triage"));
            String appSource = String.valueOf(event.getOrDefault("appSource", "Go-Seek"));
            String priority = String.valueOf(event.getOrDefault("priority", "MEDIUM"));
            long ticketId = event.get("ticketId") instanceof Number n ? n.longValue() : Math.abs(ticketCode.hashCode());

            StartAiRunRequest req = new StartAiRunRequest(
                    ticketCode, appSource, title, title, priority,
                    null, "kafka-" + ticketCode, "kafka-consumer",
                    List.of(), List.of(), Map.of()
            );
            orchestrator.startRun(ticketId, req, "kafka-consumer", null);
        } catch (Exception ex) {
            log.warn("Kafka ticket-created AI triage skipped: {}", ex.getMessage());
        }
    }
}
