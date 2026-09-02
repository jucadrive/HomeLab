package com.example.homelab.outbox.application;

import com.example.homelab.outbox.domain.OutboxEvent;
import com.example.homelab.outbox.domain.OutboxEventStatus;
import com.example.homelab.outbox.repository.OutboxEventRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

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

    @Scheduled(fixedDelayString = "${app.kafka.outbox.publish-delay}")
    @Transactional
    public void publishPendingEvents() {
        List<OutboxEvent> events = outboxEventRepository
                .findTop100ByStatusInOrderByIdAsc(
                        List.of(
                                OutboxEventStatus.PENDING,
                                OutboxEventStatus.FAILED
                        )
                );

        for (OutboxEvent event: events) {
            try {
                kafkaTemplate.send(
                        allocationReservedTopic,
                        event.getAggregateId().toString(),
                        event.getPayload()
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
                event.markFailed();

                log.warn(
                        "Failed to publish outbox event. outboxEventId={}, retryCount={}",
                        event.getId(),
                        event.getRetryCount(),
                        e
                );
            }
        }

    }
}
