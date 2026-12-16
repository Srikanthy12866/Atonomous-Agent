package com.srikanth.aiagent.repository;

import com.srikanth.aiagent.entity.TicketAiRun;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface TicketAiRunRepository extends JpaRepository<TicketAiRun, Long> {
    List<TicketAiRun> findAllByOrderByCreatedAtDesc();
    List<TicketAiRun> findByStatusOrderByCreatedAtDesc(String status);
    List<TicketAiRun> findByStatusIn(Collection<String> statuses);
    List<TicketAiRun> findByTicketIdOrderByCreatedAtDesc(Long ticketId);
    Optional<TicketAiRun> findByIdAndTicketId(Long id, Long ticketId);
    Optional<TicketAiRun> findFirstByTicketIdAndIdempotencyKey(Long ticketId, String idempotencyKey);
    boolean existsByTicketIdAndStatusIn(Long ticketId, Collection<String> statuses);
}
