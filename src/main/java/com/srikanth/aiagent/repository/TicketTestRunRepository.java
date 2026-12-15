package com.srikanth.aiagent.repository;

import com.srikanth.aiagent.entity.TicketTestRun;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface TicketTestRunRepository extends JpaRepository<TicketTestRun, Long> {
    List<TicketTestRun> findByAiRunIdOrderByIdAsc(Long aiRunId);
}
