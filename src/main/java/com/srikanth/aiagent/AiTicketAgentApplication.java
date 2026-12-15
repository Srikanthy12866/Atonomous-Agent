package com.srikanth.aiagent;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableAsync;

@SpringBootApplication
@EnableAsync
public class AiTicketAgentApplication {
    public static void main(String[] args) {
        SpringApplication.run(AiTicketAgentApplication.class, args);
    }
}
