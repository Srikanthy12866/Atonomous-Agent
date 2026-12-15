package com.srikanth.aiagent.repository;

import com.srikanth.aiagent.entity.TicketApproval;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface TicketApprovalRepository extends JpaRepository<TicketApproval, Long> {
    List<TicketApproval> findByAiRunIdOrderByCreatedAtDesc(Long aiRunId);
    List<TicketApproval> findByTicketIdOrderByCreatedAtDesc(Long ticketId);
}
