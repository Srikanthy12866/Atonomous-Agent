package com.srikanth.aiagent.entity;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "ticket_ai_patches", indexes = {
        @Index(name = "idx_ai_patches_run", columnList = "ai_run_id")
})
public class TicketAiPatch {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "ai_run_id", nullable = false)
    private Long aiRunId;

    @Column(name = "repository_name", length = 120)
    private String repositoryName;

    @Column(name = "pull_request_number")
    private Integer pullRequestNumber;

    @Column(name = "merge_commit_sha", length = 64)
    private String mergeCommitSha;

    @Column(name = "merge_status", length = 40)
    private String mergeStatus;

    @Column(name = "deploy_status", length = 40)
    private String deployStatus;

    @Column(name = "deploy_detail", columnDefinition = "TEXT")
    private String deployDetail;

    @Column(name = "branch_name", length = 160)
    private String branchName;

    @Column(name = "base_commit_sha", length = 64)
    private String baseCommitSha;

    @Column(name = "commit_sha", length = 64)
    private String commitSha;

    @Column(name = "diff_content", columnDefinition = "TEXT")
    private String diffContent;

    @Column(name = "changed_files_json", columnDefinition = "TEXT")
    private String changedFilesJson;

    @Column(columnDefinition = "TEXT")
    private String explanation;

    @Column(name = "patch_checksum", length = 128)
    private String patchChecksum;

    @Column(name = "pull_request_url", length = 500)
    private String pullRequestUrl;

    @Column(name = "pull_request_status", length = 40)
    private String pullRequestStatus;

    @Column(name = "scope_validated", nullable = false)
    private boolean scopeValidated = false;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @PrePersist
    void onCreate() {
        createdAt = Instant.now();
    }

    public Long getId() { return id; }
    public String getRepositoryName() { return repositoryName; }
    public void setRepositoryName(String repositoryName) { this.repositoryName = repositoryName; }
    public Integer getPullRequestNumber() { return pullRequestNumber; }
    public void setPullRequestNumber(Integer pullRequestNumber) { this.pullRequestNumber = pullRequestNumber; }
    public String getMergeCommitSha() { return mergeCommitSha; }
    public void setMergeCommitSha(String mergeCommitSha) { this.mergeCommitSha = mergeCommitSha; }
    public String getMergeStatus() { return mergeStatus; }
    public void setMergeStatus(String mergeStatus) { this.mergeStatus = mergeStatus; }
    public String getDeployStatus() { return deployStatus; }
    public void setDeployStatus(String deployStatus) { this.deployStatus = deployStatus; }
    public String getDeployDetail() { return deployDetail; }
    public void setDeployDetail(String deployDetail) { this.deployDetail = deployDetail; }
    public void setId(Long id) { this.id = id; }
    public Long getAiRunId() { return aiRunId; }
    public void setAiRunId(Long aiRunId) { this.aiRunId = aiRunId; }
    public String getBranchName() { return branchName; }
    public void setBranchName(String branchName) { this.branchName = branchName; }
    public String getBaseCommitSha() { return baseCommitSha; }
    public void setBaseCommitSha(String baseCommitSha) { this.baseCommitSha = baseCommitSha; }
    public String getCommitSha() { return commitSha; }
    public void setCommitSha(String commitSha) { this.commitSha = commitSha; }
    public String getDiffContent() { return diffContent; }
    public void setDiffContent(String diffContent) { this.diffContent = diffContent; }
    public String getChangedFilesJson() { return changedFilesJson; }
    public void setChangedFilesJson(String changedFilesJson) { this.changedFilesJson = changedFilesJson; }
    public String getExplanation() { return explanation; }
    public void setExplanation(String explanation) { this.explanation = explanation; }
    public String getPatchChecksum() { return patchChecksum; }
    public void setPatchChecksum(String patchChecksum) { this.patchChecksum = patchChecksum; }
    public String getPullRequestUrl() { return pullRequestUrl; }
    public void setPullRequestUrl(String pullRequestUrl) { this.pullRequestUrl = pullRequestUrl; }
    public String getPullRequestStatus() { return pullRequestStatus; }
    public void setPullRequestStatus(String pullRequestStatus) { this.pullRequestStatus = pullRequestStatus; }
    public boolean isScopeValidated() { return scopeValidated; }
    public void setScopeValidated(boolean scopeValidated) { this.scopeValidated = scopeValidated; }
    public Instant getCreatedAt() { return createdAt; }
}
