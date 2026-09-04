package com.example.homelab.outbox.application;

import com.example.homelab.kafka.common.KafkaEventHeaders;
import com.example.homelab.outbox.domain.OutboxEvent;
import com.example.homelab.outbox.domain.OutboxEventStatus;
import com.example.homelab.outbox.repository.OutboxEventRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.ExecutionException;

@Component
@RequiredArgsConstructor
@Slf4j
public class OutboxEventPublisher {

    private final OutboxEventRepository outboxEventRepository;
    private final KafkaTemplate<String, String> kafkaTemplate;

    @Value("${app.kafka.topics.allocation-reserved}")
    private String allocationReservedTopic;

    @Value("${app.kafka.outbox.retry.max-attempts}")
    private int maxAttempts;

    @Value("${app.kafka.outbox.retry.initial-backoff-ms}")
    private long initialBackoffMs;

    @Value("${app.kafka.outbox.retry.max-backoff-ms}")
    private long maxBackoffMs;

    @Scheduled(fixedDelayString = "${app.kafka.outbox.publish-delay}")
    @Transactional
    public void publishPendingEvents() {
        List<OutboxEvent> events = outboxEventRepository
                .findTop100ByStatusInAndNextAttemptAtLessThanEqualOrderByIdAsc(
                        List.of(
                                OutboxEventStatus.PENDING,
                                OutboxEventStatus.FAILED
                        ),
                        LocalDateTime.now()
                );

        for (OutboxEvent event: events) {
            try {
                kafkaTemplate.send(
                        MessageBuilder.withPayload(event.getPayload())
                                .setHeader(
                                        KafkaHeaders.TOPIC,
                                        allocationReservedTopic
                                )
                                .setHeader(
                                        KafkaHeaders.KEY,
                                        event.getAggregateId().toString()
                                )
                                .setHeader(
                                        KafkaEventHeaders.OUTBOX_EVENT_ID,
                                        event.getId().toString()
                                )
                                .build()
                ).get();

                event.markPublished();

                log.info(
                        "Published outbox event. outboxEventId={}, aggregateId={}",
                        event.getId(),
                        event.getAggregateId()
                );
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();

                throw new IllegalStateException(
                        "Interrupted while publishing outbox event",
                        e
                );
            } catch (ExecutionException | RuntimeException e) {
                int nextAttempts = event.getRetryCount() + 1;

                event.markFailed(
                        maxAttempts,
                        retryDelay(nextAttempts)
                );

                log.warn(
                        "Failed to publish outbox event. outboxEventId={}, retryCount={}, status={}, nextAttemptAt={}",
                        event.getId(),
                        event.getRetryCount(),
                        event.getStatus(),
                        event.getNextAttemptAt(),
                        e
                );
            }
        }
    }

    private Duration retryDelay(int attempt) {
        long multiplier = 1L << Math.min(attempt - 1, 30);
        long delay = Math.min(
                maxBackoffMs,
                initialBackoffMs * multiplier
        );

        return Duration.ofMillis(delay);
    }
}
