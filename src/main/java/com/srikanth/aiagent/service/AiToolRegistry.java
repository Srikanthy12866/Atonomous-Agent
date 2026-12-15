package com.srikanth.aiagent.service;

import com.srikanth.aiagent.dto.AnalyzeTicketRequest;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Strictly allowlisted read-only tool registry. Rejects any unallowlisted tool invocation.
 */
@Component
public class AiToolRegistry {

    public static final Set<String> ALLOWLISTED_TOOLS = Set.of(
            "read_ticket",
            "read_sanitized_diagnostics",
            "search_similar_tickets",
            "search_docs",
            "check_service_health"
    );

    private final AiSanitizer sanitizer;

    public AiToolRegistry(AiSanitizer sanitizer) {
        this.sanitizer = sanitizer;
    }

    public boolean isAllowed(String toolName) {
        return toolName != null && ALLOWLISTED_TOOLS.contains(toolName);
    }

    public Object invokeReadOnlyTool(String toolName, AnalyzeTicketRequest request) {
        if (!isAllowed(toolName)) {
            throw new SecurityException("Tool not in AI allowlist: " + toolName);
        }
        return switch (toolName) {
            case "read_ticket" -> Map.of(
                    "ticketCode", request.ticketCode() == null ? "" : request.ticketCode(),
                    "appSource", request.appSource() == null ? "" : request.appSource(),
                    "title", sanitizer.sanitize(request.title()),
                    "description", sanitizer.sanitize(request.description()),
                    "priority", request.priority() == null ? "MEDIUM" : request.priority()
            );
            case "read_sanitized_diagnostics" -> Map.of(
                    "hasDiagnostics", request.sanitizedSystemInfo() != null && !request.sanitizedSystemInfo().isBlank(),
                    "sanitizedSystemInfo", sanitizer.sanitize(request.sanitizedSystemInfo())
            );
            case "search_similar_tickets" -> request.similarTickets() == null ? List.of() : request.similarTickets();
            case "search_docs" -> request.runbookHints() == null ? List.of() : request.runbookHints();
            case "check_service_health" -> request.serviceHealth() == null ? Map.of() : request.serviceHealth();
            default -> throw new SecurityException("Tool not in AI allowlist: " + toolName);
        };
    }
}
