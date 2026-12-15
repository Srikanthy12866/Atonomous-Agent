package com.srikanth.aiagent.service;

import com.srikanth.aiagent.dto.AiStructuredOutput;
import com.srikanth.aiagent.dto.AnalyzeTicketRequest;

public interface AiProvider {
    String providerName();
    String modelName();
    AiStructuredOutput analyze(AnalyzeTicketRequest request);
}
