package com.example.homelab.outbox.exception;

import com.example.homelab.outbox.domain.OutboxEventStatus;

public class OutboxReplayNotAllowedException extends RuntimeException {

    public OutboxReplayNotAllowedException(Long eventId, OutboxEventStatus status) {
        super(
                "DEAD 상태의 Outbox 이벤트만 재발행할 수 있습니다. "
                + "eventId=" + eventId
                + ", status=" + status
        );
    }
}
