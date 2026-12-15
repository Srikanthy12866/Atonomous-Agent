package com.srikanth.aiagent.entity;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "ticket_approvals", indexes = {
        @Index(name = "idx_ai_approvals_ticket", columnList = "ticket_id"),
        @Index(name = "idx_ai_approvals_run", columnList = "ai_run_id")
})
public class TicketApproval {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "ticket_id", nullable = false)
    private Long ticketId;

    @Column(name = "ai_run_id", nullable = false)
    private Long aiRunId;

    @Column(name = "reviewer_email", nullable = false, length = 190)
    private String reviewerEmail;

    @Column(nullable = false, length = 30)
    private String decision;

    @Column(columnDefinition = "TEXT")
    private String comment;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @PrePersist
    void onCreate() {
        createdAt = Instant.now();
    }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getTicketId() { return ticketId; }
    public void setTicketId(Long ticketId) { this.ticketId = ticketId; }
    public Long getAiRunId() { return aiRunId; }
    public void setAiRunId(Long aiRunId) { this.aiRunId = aiRunId; }
    public String getReviewerEmail() { return reviewerEmail; }
    public void setReviewerEmail(String reviewerEmail) { this.reviewerEmail = reviewerEmail; }
    public String getDecision() { return decision; }
    public void setDecision(String decision) { this.decision = decision; }
    public String getComment() { return comment; }
    public void setComment(String comment) { this.comment = comment; }
    public Instant getCreatedAt() { return createdAt; }
}
