package com.srikanth.aiagent.repository;

import com.srikanth.aiagent.entity.TicketAiPatch;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface TicketAiPatchRepository extends JpaRepository<TicketAiPatch, Long> {
    Optional<TicketAiPatch> findFirstByAiRunIdOrderByCreatedAtDesc(Long aiRunId);
    List<TicketAiPatch> findByAiRunIdOrderByIdAsc(Long aiRunId);
}
