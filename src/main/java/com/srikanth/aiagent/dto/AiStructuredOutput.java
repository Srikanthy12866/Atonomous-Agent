package com.srikanth.aiagent.dto;

import java.util.List;

public record AiStructuredOutput(
        String category,
        String severity,
        String summary,
        String diagnosis,
        List<String> missingInformation,
        List<String> recommendedActions,
        List<TestPlanItem> testPlan,
        String riskLevel,
        double confidenceScore,
        boolean requiresHumanApproval,
        PatchProposal patchProposal
) {
    public AiStructuredOutput(
            String category,
            String severity,
            String summary,
            String diagnosis,
            List<String> missingInformation,
            List<String> recommendedActions,
            List<TestPlanItem> testPlan,
            String riskLevel,
            double confidenceScore,
            boolean requiresHumanApproval) {
        this(category, severity, summary, diagnosis, missingInformation, recommendedActions,
                testPlan, riskLevel, confidenceScore, requiresHumanApproval, null);
    }

    public record TestPlanItem(String testKey, String reason) {}

    public record PatchProposal(
            String repository,
            String branchName,
            List<String> changedFiles,
            String unifiedDiff,
            String explanation
    ) {}
}
