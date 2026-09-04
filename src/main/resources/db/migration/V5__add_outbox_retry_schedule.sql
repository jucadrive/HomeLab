ALTER TABLE outbox_event
    ADD COLUMN next_attempt_at TIMESTAMP;

UPDATE outbox_event
SET next_attempt_at = occurred_at
WHERE status IN ('PENDING', 'FAILED');

ALTER TABLE outbox_event
DROP CONSTRAINT chk_outbox_event_status;

ALTER TABLE outbox_event
    ADD CONSTRAINT chk_outbox_event_status
        CHECK (status IN ('PENDING', 'PUBLISHED', 'FAILED', 'DEAD'));

DROP INDEX idx_outbox_event_status_id;

CREATE INDEX idx_outbox_event_status_next_attempt_id
    ON outbox_event (status, next_attempt_at, id);

COMMENT ON COLUMN outbox_event.next_attempt_at IS
    '다음 Kafka publish 재시도 가능 시각. DEAD/PUBLISHED는 NULL';