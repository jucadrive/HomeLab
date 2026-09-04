package com.example.homelab.kafka.consumer.repository;

import com.example.homelab.kafka.consumer.domain.ProcessedEvent;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ProcessedEventRepository extends JpaRepository<ProcessedEvent, Long> {

    @Modifying
    @Query(
            value = """
                    INSERT INTO processed_event (
                    event_id,
                    consumer_name,
                    processed_at
                    )
                    VALUES (
                    :eventId,
                    :consumerName,
                    CURRENT_TIMESTAMP
                    )
                    ON CONFLICT (event_id, consumer_name) DO NOTHING
                    """,
            nativeQuery = true
    )
    int insertIfAbsent(
            @Param("eventId") Long eventId,
            @Param("consumerName") String consumerName
    );
}
