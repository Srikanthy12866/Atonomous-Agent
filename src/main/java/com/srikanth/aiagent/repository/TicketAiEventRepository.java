package com.srikanth.aiagent.repository;

import com.srikanth.aiagent.entity.TicketAiEvent;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface TicketAiEventRepository extends JpaRepository<TicketAiEvent, Long> {
    List<TicketAiEvent> findByAiRunIdOrderByCreatedAtAscIdAsc(Long aiRunId);
}
