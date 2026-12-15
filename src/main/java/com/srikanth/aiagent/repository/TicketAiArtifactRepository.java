package com.srikanth.aiagent.repository;

import com.srikanth.aiagent.entity.TicketAiArtifact;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface TicketAiArtifactRepository extends JpaRepository<TicketAiArtifact, Long> {
    List<TicketAiArtifact> findByAiRunIdOrderByIdAsc(Long aiRunId);
}
