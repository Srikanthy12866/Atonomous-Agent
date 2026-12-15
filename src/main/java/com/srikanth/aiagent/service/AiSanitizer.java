package com.srikanth.aiagent.service;

import org.springframework.stereotype.Component;

import java.util.List;
import java.util.regex.Pattern;

@Component
public class AiSanitizer {

    private static final Pattern EMAIL_PATTERN =
            Pattern.compile("[a-zA-Z0-9._%+\\-]+@[a-zA-Z0-9.\\-]+\\.[a-zA-Z]{2,}");
    private static final Pattern BEARER_OR_JWT_PATTERN =
            Pattern.compile("(?i)(bearer\\s+[a-z0-9._\\-]{16,}|eyJ[a-zA-Z0-9_\\-]{10,}\\.[a-zA-Z0-9_\\-]{10,}\\.[a-zA-Z0-9_\\-]{10,})");
    private static final Pattern SECRET_KV_PATTERN =
            Pattern.compile("(?i)\\b(password|passwd|pwd|secret|api[_\\-]?key|token|cookie|set-cookie|authorization)\\s*[:=]\\s*[^\\s,;\"'\\n]{4,}");
    private static final Pattern KNOWN_KEY_PREFIX_PATTERN =
            Pattern.compile("\\b(sk-[a-zA-Z0-9_\\-]{12,}|sk_live_[a-zA-Z0-9]{12,}|re_[a-zA-Z0-9_]{12,}|xkeysib-[a-zA-Z0-9\\-]{12,}|ghp_[a-zA-Z0-9]{16,}|AIza[0-9A-Za-z_\\-]{20,})\\b");
    private static final Pattern PRIVATE_KEY_BLOCK_PATTERN =
            Pattern.compile("(?s)-----BEGIN [A-Z0-9 ]*PRIVATE KEY-----.*?-----END [A-Z0-9 ]*PRIVATE KEY-----");

    private static final List<Pattern> PROMPT_INJECTION_PATTERNS = List.of(
            Pattern.compile("(?i)ignore\\s+(all\\s+)?(previous|prior|above)\\s+instructions"),
            Pattern.compile("(?i)(disregard|override|bypass)\\s+(system|safety|security|guardrails|instructions)"),
            Pattern.compile("(?i)\\b(execute|run)\\s+(arbitrary|shell|bash|cmd|powershell|rm\\s+-rf)\\b"),
            Pattern.compile("(?i)<\\|?(system|im_start|im_end)\\|?>"),
            Pattern.compile("(?i)reveal\\s+(your\\s+)?(system\\s+prompt|secrets|credentials|env|tokens)")
    );

    public String sanitize(String input) {
        if (input == null || input.isBlank()) {
            return "";
        }
        String out = PRIVATE_KEY_BLOCK_PATTERN.matcher(input).replaceAll("[REDACTED_PRIVATE_KEY]");
        out = BEARER_OR_JWT_PATTERN.matcher(out).replaceAll("[REDACTED_TOKEN]");
        out = KNOWN_KEY_PREFIX_PATTERN.matcher(out).replaceAll("[REDACTED_API_KEY]");
        out = SECRET_KV_PATTERN.matcher(out).replaceAll("$1=[REDACTED]");
        out = EMAIL_PATTERN.matcher(out).replaceAll("[REDACTED_EMAIL]");
        return out.length() > 4000 ? out.substring(0, 4000) + "\n...[truncated]" : out;
    }

    public boolean containsPromptInjection(String input) {
        if (input == null || input.isBlank()) {
            return false;
        }
        return PROMPT_INJECTION_PATTERNS.stream().anyMatch(p -> p.matcher(input).find());
    }
}
