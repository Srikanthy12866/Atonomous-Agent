package com.srikanth.aiagent.service;

import com.srikanth.aiagent.dto.AiStructuredOutput;
import com.srikanth.aiagent.dto.AnalyzeTicketRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * Deterministic read-only triage & diagnosis provider used when no external LLM API key is configured.
 */
@Component
public class HeuristicAiProvider implements AiProvider {

    private final String modelName;

    public HeuristicAiProvider(@Value("${app.ai.heuristic-model:heuristic-triage-v1}") String modelName) {
        this.modelName = modelName;
    }

    @Override
    public String providerName() {
        return "heuristic";
    }

    @Override
    public String modelName() {
        return modelName;
    }

    @Override
    public AiStructuredOutput analyze(AnalyzeTicketRequest request) {
        String text = ((request.title() == null ? "" : request.title()) + " "
                + (request.description() == null ? "" : request.description())).toLowerCase();

        String category = "OTHER";
        String severity = normalizeSeverity(request.priority());
        String riskLevel = "MEDIUM";
        double confidence = 0.78;
        List<String> missing = new ArrayList<>();
        List<String> actions = new ArrayList<>();
        List<AiStructuredOutput.TestPlanItem> testPlan = new ArrayList<>();

        if (text.contains("auth") || text.contains("jwt") || text.contains("login") || text.contains("otp") || text.contains("401") || text.contains("403")) {
            category = "AUTH_SECURITY";
            riskLevel = "HIGH";
            confidence = 0.85;
            actions.add("Verify JWT secret alignment and token expiration claims across auth-service and callers");
            actions.add("Inspect auth-service /api/health and recent rate-limiting/bot-protection logs");
            testPlan.add(new AiStructuredOutput.TestPlanItem("backend.security", "Validates authentication and RBAC guards"));
        } else if (text.contains("mail") || text.contains("email") || text.contains("smtp") || text.contains("resend") || text.contains("brevo")) {
            category = "EMAIL_DELIVERY";
            riskLevel = "MEDIUM";
            confidence = 0.84;
            actions.add("Check email-service /api/health and internal delivery status");
            actions.add("Verify Gmail Apps Script bridge quota and Brevo/Resend overflow configuration");
            testPlan.add(new AiStructuredOutput.TestPlanItem("backend.unit", "Validates email notification dispatch flow"));
        } else if (text.contains("cpu") || text.contains("gpu") || text.contains("sensor") || text.contains("sysfs") || text.contains("battery") || text.contains("hardware")) {
            category = "HARDWARE_TELEMETRY";
            riskLevel = "LOW";
            confidence = 0.82;
            actions.add("Review sanitized host diagnostics and OS/driver permission limits");
            testPlan.add(new AiStructuredOutput.TestPlanItem("diagnostics.readonly", "Verifies read-only hardware telemetry snapshot"));
        } else if (text.contains("ui") || text.contains("css") || text.contains("button") || text.contains("modal") || text.contains("page") || text.contains("theme")) {
            category = "FRONTEND_UI";
            riskLevel = "LOW";
            confidence = 0.80;
            actions.add("Reproduce UI state in frontend unit/component tests and verify production Vite build");
            testPlan.add(new AiStructuredOutput.TestPlanItem("frontend.unit", "Validates frontend UI components and negative cases"));
            testPlan.add(new AiStructuredOutput.TestPlanItem("frontend.build", "Verifies production bundle compilation"));
        } else {
            category = "BACKEND_FAILURE";
            actions.add("Inspect backend logs, service health, and reproduce with focused unit tests");
            testPlan.add(new AiStructuredOutput.TestPlanItem("backend.unit", "Validates affected backend service behavior"));
        }

        if (request.sanitizedSystemInfo() == null || request.sanitizedSystemInfo().isBlank()) {
            missing.add("Sanitized runtime/environment diagnostics (OS, app version, or trace ID)");
        }
        if (request.description() == null || request.description().trim().length() < 20) {
            missing.add("Detailed reproduction steps and expected vs. actual behavior");
        }

        String summary = "Triage for [" + category + "]: " + truncate(request.title(), 120);
        String diagnosis = "Classified under " + category + " (source: "
                + (request.appSource() == null ? "Unknown" : request.appSource())
                + "). Recommended verification covers " + testPlan.size()
                + " allowlisted check(s). Human review is required before marking resolved.";

        return new AiStructuredOutput(
                category,
                severity,
                summary,
                diagnosis,
                missing,
                actions,
                testPlan,
                riskLevel,
                confidence,
                true
        );
    }

    private String normalizeSeverity(String priority) {
        if (priority == null) return "MEDIUM";
        return switch (priority.trim().toUpperCase()) {
            case "LOW", "MEDIUM", "HIGH", "CRITICAL" -> priority.trim().toUpperCase();
            default -> "MEDIUM";
        };
    }

    private String truncate(String s, int max) {
        if (s == null) return "Untitled ticket";
        return s.length() <= max ? s : s.substring(0, max - 3) + "...";
    }
}
