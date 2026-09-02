CREATE TABLE outbox_event
(
    id              BIGSERIAL PRIMARY KEY,
    aggregate_type  VARCHAR(50)  NOT NULL,
    aggregate_id    BIGINT       NOT NULL,
    event_type      VARCHAR(100) NOT NULL,
    payload         JSONB        NOT NULL,
    status          VARCHAR(20)  NOT NULL DEFAULT 'PENDING',
    retry_count     INTEGER      NOT NULL DEFAULT 0,
    occurred_at     TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    published_at    TIMESTAMP,

    CONSTRAINT chk_outbox_event_status
        CHECK (status IN ('PENDING', 'PUBLISHED', 'FAILED')),
    CONSTRAINT chk_outbox_event_retry_count
        CHECK (retry_count >= 0)
);

CREATE INDEX idx_outbox_event_status_id
    ON outbox_event (status, id);

COMMENT ON TABLE outbox_event IS
    'DB transaction과 Kafka publish 사이의 dual-write 문제를 해결하기 위한 Outbox 이벤트';
