package com.example.homelab.outbox.repository;

import com.example.homelab.outbox.domain.OutboxEvent;
import com.example.homelab.outbox.domain.OutboxEventStatus;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDateTime;
import java.util.List;

public interface OutboxEventRepository extends JpaRepository<OutboxEvent, Long> {

    List<OutboxEvent> findTop100ByStatusInAndNextAttemptAtLessThanEqualOrderByIdAsc(
            List<OutboxEventStatus> statuses,
            LocalDateTime now
    );
}
