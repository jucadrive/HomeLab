package com.example.homelab.outbox.api.dto;

import com.example.homelab.outbox.domain.OutboxEvent;

import java.time.LocalDateTime;

public record OutboxReplayResponse(
        Long eventId,
        String status,
        int retryCount,
        LocalDateTime nextAttemptAt
) {
    public static OutboxReplayResponse from(OutboxEvent event) {
        return new OutboxReplayResponse(
                event.getId(),
                event.getStatus().name(),
                event.getRetryCount(),
                event.getNextAttemptAt()
        );
    }
}
