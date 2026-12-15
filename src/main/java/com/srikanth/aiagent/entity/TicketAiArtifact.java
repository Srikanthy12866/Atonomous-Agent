package com.srikanth.aiagent.entity;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "ticket_ai_artifacts", indexes = {
        @Index(name = "idx_ai_artifacts_run", columnList = "ai_run_id")
})
public class TicketAiArtifact {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "ai_run_id", nullable = false)
    private Long aiRunId;

    @Column(name = "artifact_type", nullable = false, length = 60)
    private String artifactType;

    @Column(name = "file_name", nullable = false, length = 180)
    private String fileName;

    @Column(name = "storage_reference", nullable = false, length = 500)
    private String storageReference;

    @Column(length = 128)
    private String checksum;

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
    public String getArtifactType() { return artifactType; }
    public void setArtifactType(String artifactType) { this.artifactType = artifactType; }
    public String getFileName() { return fileName; }
    public void setFileName(String fileName) { this.fileName = fileName; }
    public String getStorageReference() { return storageReference; }
    public void setStorageReference(String storageReference) { this.storageReference = storageReference; }
    public String getChecksum() { return checksum; }
    public void setChecksum(String checksum) { this.checksum = checksum; }
    public Instant getCreatedAt() { return createdAt; }
}
