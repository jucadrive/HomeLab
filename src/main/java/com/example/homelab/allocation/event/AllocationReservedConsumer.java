package com.example.homelab.allocation.event;

import com.example.homelab.kafka.common.KafkaEventHeaders;
import com.example.homelab.kafka.consumer.repository.ProcessedEventRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.Header;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;

@Component
@RequiredArgsConstructor
@Slf4j
public class AllocationReservedConsumer {

    private static final String CONSUMER_NAME = "allocation-reserved-consumer";

    private final ProcessedEventRepository processedEventRepository;

    @KafkaListener(
            topics = "${app.kafka.topics.allocation-reserved}",
            groupId = "${spring.kafka.consumer.group-id}"
    )
    @Transactional
    public void consume(ConsumerRecord<String, String> record) {

        Long eventId = extractEventId(record);

        int insertedRows = processedEventRepository.insertIfAbsent(eventId, CONSUMER_NAME);

        if (insertedRows == 0) {
            log.info("Skipped duplicate AllocationReserved event. eventId={}", eventId);
            return;
        }

        // 이 위치에 실제 후속 처리를 추가한다.
        // 예: 알림 발송 요청, 피킹 작업 생성, 분석 이벤트 적재 등
        log.info(
                "Consumed AllocationReserved event. topic={}, partition={}, offset={}, key={}, payload={}",
                record.topic(),
                record.partition(),
                record.offset(),
                record.key(),
                record.value()
        );
    }

    private Long extractEventId(ConsumerRecord<String, String> record) {
        Header header = record.headers().lastHeader(KafkaEventHeaders.OUTBOX_EVENT_ID);

        if (header == null) {
            throw new IllegalStateException("Kafka message does not contain outbox event ID");
        }

        return Long.parseLong(new String(header.value(), StandardCharsets.UTF_8));
    }
}
