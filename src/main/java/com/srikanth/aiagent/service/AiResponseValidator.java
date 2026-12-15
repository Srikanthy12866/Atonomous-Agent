package com.srikanth.aiagent.service;

import com.srikanth.aiagent.dto.AiStructuredOutput;
import org.springframework.stereotype.Component;

import java.util.Set;

@Component
public class AiResponseValidator {

    public static final Set<String> ALLOWED_CATEGORIES = Set.of(
            "BACKEND_FAILURE", "FRONTEND_UI", "HARDWARE_TELEMETRY", "AUTH_SECURITY",
            "EMAIL_DELIVERY", "CONFIGURATION", "DOCUMENTATION", "OTHER"
    );
    public static final Set<String> ALLOWED_SEVERITIES = Set.of("LOW", "MEDIUM", "HIGH", "CRITICAL");
    public static final Set<String> ALLOWED_RISK_LEVELS = Set.of("LOW", "MEDIUM", "HIGH");
    public static final Set<String> ALLOWED_TEST_KEYS = Set.of(
            "backend.unit", "backend.security", "frontend.unit", "frontend.build", "diagnostics.readonly"
    );

    public void validate(AiStructuredOutput out) {
        if (out == null) {
            throw new IllegalArgumentException("AI output cannot be null");
        }
        if (out.category() == null || !ALLOWED_CATEGORIES.contains(out.category())) {
            throw new IllegalArgumentException("Unsupported AI category: " + out.category());
        }
        if (out.severity() == null || !ALLOWED_SEVERITIES.contains(out.severity())) {
            throw new IllegalArgumentException("Unsupported AI severity: " + out.severity());
        }
        if (out.summary() == null || out.summary().isBlank() || out.summary().length() > 500) {
            throw new IllegalArgumentException("AI summary must be non-blank and <= 500 chars");
        }
        if (out.diagnosis() == null || out.diagnosis().isBlank() || out.diagnosis().length() > 4000) {
            throw new IllegalArgumentException("AI diagnosis must be non-blank and <= 4000 chars");
        }
        if (out.riskLevel() == null || !ALLOWED_RISK_LEVELS.contains(out.riskLevel())) {
            throw new IllegalArgumentException("Unsupported AI riskLevel: " + out.riskLevel());
        }
        if (Double.isNaN(out.confidenceScore()) || out.confidenceScore() < 0.0 || out.confidenceScore() > 1.0) {
            throw new IllegalArgumentException("confidenceScore must be between 0.0 and 1.0");
        }
        if (!"LOW".equals(out.riskLevel()) && !out.requiresHumanApproval()) {
            throw new IllegalArgumentException("Medium and high risk AI outputs must require human approval");
        }
        if (out.testPlan() != null) {
            for (var item : out.testPlan()) {
                if (item == null || item.testKey() == null || !ALLOWED_TEST_KEYS.contains(item.testKey())) {
                    throw new IllegalArgumentException("Unallowlisted testKey: " + (item != null ? item.testKey() : "null"));
                }
            }
        }
    }
}
