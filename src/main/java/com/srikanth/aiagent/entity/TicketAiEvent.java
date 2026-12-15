package com.srikanth.aiagent.entity;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "ticket_ai_events", indexes = {
        @Index(name = "idx_ai_events_run", columnList = "ai_run_id")
})
public class TicketAiEvent {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "ai_run_id", nullable = false)
    private Long aiRunId;

    @Column(name = "event_type", nullable = false, length = 60)
    private String eventType;

    @Column(columnDefinition = "TEXT", nullable = false)
    private String message;

    @Column(name = "metadata_json", columnDefinition = "TEXT")
    private String metadataJson;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @PrePersist
    void onCreate() {
        createdAt = Instant.now();
    }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getAiRunId() { return aiRunId; }
    public void setAiRunId(Long aiRunId) { this.aiRunId = aiRunId; }
    public String getEventType() { return eventType; }
    public void setEventType(String eventType) { this.eventType = eventType; }
    public String getMessage() { return message; }
    public void setMessage(String message) { this.message = message; }
    public String getMetadataJson() { return metadataJson; }
    public void setMetadataJson(String metadataJson) { this.metadataJson = metadataJson; }
    public Instant getCreatedAt() { return createdAt; }
}
