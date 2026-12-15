package com.srikanth.aiagent.dto;

import java.util.List;
import java.util.Map;

public record AnalyzeTicketRequest(
        String ticketCode,
        String appSource,
        String title,
        String description,
        String priority,
        String sanitizedSystemInfo,
        List<Map<String, Object>> similarTickets,
        List<Map<String, String>> runbookHints,
        Map<String, Object> serviceHealth
) {}
