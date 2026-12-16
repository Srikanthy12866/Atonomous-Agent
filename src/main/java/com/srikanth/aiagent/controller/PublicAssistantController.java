package com.srikanth.aiagent.controller;

import com.srikanth.aiagent.service.PortfolioAssistantService;
import com.srikanth.aiagent.service.PortfolioAssistantService.ChatRequest;
import com.srikanth.aiagent.service.PortfolioAssistantService.ChatResponse;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * Public, per-IP rate-limited AI Assistant endpoint accessible to all portfolio visitors and logged-in users.
 */
@RestController
@RequestMapping("/api/public/assistant")
public class PublicAssistantController {

    private final PortfolioAssistantService assistantService;

    public PublicAssistantController(PortfolioAssistantService assistantService) {
        this.assistantService = assistantService;
    }

    @PostMapping("/chat")
    public ResponseEntity<?> chat(
            @RequestBody(required = false) ChatRequest request,
            HttpServletRequest servletRequest) {
        String clientIp = extractClientIp(servletRequest);
        if (!assistantService.allowRequest(clientIp)) {
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .body(Map.of("error", "Rate limit reached. Please wait a minute before sending more questions."));
        }
        try {
            ChatResponse response = assistantService.answer(request);
            return ResponseEntity.ok(response);
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.badRequest().body(Map.of("error", ex.getMessage()));
        }
    }

    private static String extractClientIp(HttpServletRequest req) {
        if (req == null) return "unknown";
        String xff = req.getHeader("X-Forwarded-For");
        if (xff != null && !xff.isBlank()) {
            return xff.split(",")[0].trim();
        }
        return req.getRemoteAddr() != null ? req.getRemoteAddr() : "unknown";
    }
}
