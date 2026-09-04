package com.example.homelab.outbox.application;

import com.example.homelab.outbox.domain.OutboxEvent;
import com.example.homelab.outbox.domain.OutboxEventStatus;
import com.example.homelab.outbox.exception.OutboxEventNotFoundException;
import com.example.homelab.outbox.exception.OutboxReplayNotAllowedException;
import com.example.homelab.outbox.repository.OutboxEventRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class OutboxReplayService {

    private final OutboxEventRepository outboxEventRepository;

    @Transactional
    public OutboxEvent replay(Long eventId) {
        OutboxEvent event = outboxEventRepository.findById(eventId)
                .orElseThrow(() -> new OutboxEventNotFoundException(eventId));

        if (event.getStatus() != OutboxEventStatus.DEAD) {
            throw new OutboxReplayNotAllowedException(
                    eventId,
                    event.getStatus()
            );
        }

        event.requeue();

        return event;
    }
}
