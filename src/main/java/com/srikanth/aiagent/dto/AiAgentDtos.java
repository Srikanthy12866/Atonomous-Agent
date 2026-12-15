package com.srikanth.aiagent.dto;

import java.util.List;
import java.util.Map;

public class AiAgentDtos {

    public record StartAiRunRequest(
            String ticketCode,
            String appSource,
            String title,
            String description,
            String priority,
            String systemInfo,
            String idempotencyKey,
            String requestedBy,
            List<Map<String, Object>> similarTickets,
            List<Map<String, String>> runbookHints,
            Map<String, Object> serviceHealth
    ) {}

    public record ApprovalRequest(
            String reviewerEmail,
            String comment
    ) {}

    public record ResolveRequest(
            String resolvedVersion,
            String reporterEmail,
            String comment
    ) {}

    public record ReopenRequest(
            String reason
    ) {}

    public record FeedbackRequest(
            Long runId,
            String reviewerEmail,
            String comment
    ) {}
}
