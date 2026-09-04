package com.example.homelab.outbox.exception;

public class OutboxEventNotFoundException extends RuntimeException {

    public OutboxEventNotFoundException(Long eventId) {
        super("Outbox 이벤트를 찾을 수 없습니다. eventId=" + eventId);
    }
}
