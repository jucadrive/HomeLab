package com.example.homelab.kafka.consumer.domain;

import jakarta.persistence.*;
import lombok.Getter;

import java.time.LocalDateTime;

@Entity
@Table(
        name = "processed_event",
        uniqueConstraints = @UniqueConstraint(
                name = "uk_processed_event_event_consumer",
                columnNames = {"event_id", "consumer_name"}
        )
)
@Getter
public class ProcessedEvent {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "event_id", nullable = false)
    private Long eventId;

    @Column(name = "consumer_name", nullable = false, length = 100)
    private String consumerName;

    @Column(name = "processed_at", nullable = false)
    private LocalDateTime processedAt;

    protected ProcessedEvent() {

    }

}
