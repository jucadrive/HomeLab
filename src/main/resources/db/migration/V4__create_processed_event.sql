CREATE TABLE processed_event
(
    id            BIGSERIAL PRIMARY KEY,
    event_id      BIGINT       NOT NULL,
    consumer_name VARCHAR(100) NOT NULL,
    processed_at  TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,

    CONSTRAINT uk_processed_event_event_consumer
        UNIQUE (event_id, consumer_name)
);

COMMENT ON TABLE processed_event IS
    'Kafka consumer 멱등 처리 기록';

COMMENT ON COLUMN processed_event.event_id IS
    'Producer OutboxEvent의 ID';

COMMENT ON COLUMN processed_event.consumer_name IS
    '이벤트를 처리한 consumer 식별자';