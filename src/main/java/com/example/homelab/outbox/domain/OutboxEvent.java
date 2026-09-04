package com.example.homelab.outbox.domain;

import jakarta.persistence.*;
import lombok.Getter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Duration;
import java.time.LocalDateTime;

@Entity
@Table(name = "outbox_event")
@Getter
public class OutboxEvent {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "aggregate_type", nullable = false, length = 50)
    private String aggregateType;

    @Column(name = "aggregate_id", nullable = false)
    private Long aggregateId;

    @Column(name = "event_type", nullable = false, length = 100)
    private String eventType;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false, columnDefinition = "jsonb")
    private String payload;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private OutboxEventStatus status;

    @Column(name = "retry_count", nullable = false)
    private int retryCount;

    @Column(name = "occurred_at", nullable = false, updatable = false)
    private LocalDateTime occurredAt;

    @Column(name = "published_at")
    private LocalDateTime publishedAt;

    @Column(name = "next_attempt_at")
    private LocalDateTime nextAttemptAt;

    protected OutboxEvent() {

    }

    public static OutboxEvent pending(
            String aggregateType,
            Long aggregateId,
            String eventType,
            String payload
    ) {
        OutboxEvent event = new OutboxEvent();
        LocalDateTime now = LocalDateTime.now();

        event.aggregateType = aggregateType;
        event.aggregateId = aggregateId;
        event.eventType = eventType;
        event.payload = payload;
        event.status = OutboxEventStatus.PENDING;
        event.retryCount = 0;
        event.occurredAt = now;
        event.nextAttemptAt = now;

        return event;
    }

    public void markPublished() {
        this.status = OutboxEventStatus.PUBLISHED;
        this.publishedAt = LocalDateTime.now();
        this.nextAttemptAt = null;
    }

    public void markFailed(int maxAttempts, Duration retryDelay) {
        this.retryCount++;

        if (retryCount >= maxAttempts) {
            this.status = OutboxEventStatus.DEAD;
            this.nextAttemptAt = null;
            return;
        }

        this.status = OutboxEventStatus.FAILED;
        this.nextAttemptAt = LocalDateTime.now().plus(retryDelay);
    }

    public void requeue() {
        this.status = OutboxEventStatus.PENDING;
        this.retryCount = 0;
        this.publishedAt = null;
        this.nextAttemptAt = LocalDateTime.now();
    }
}
