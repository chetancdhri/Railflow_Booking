CREATE TABLE notifications (
    id           UUID PRIMARY KEY,
    user_id      UUID         NOT NULL,
    recipient    VARCHAR(254) NOT NULL,
    type         VARCHAR(40)  NOT NULL,
    booking_id   UUID,
    subject      VARCHAR(200) NOT NULL,
    body         TEXT         NOT NULL,
    email_status VARCHAR(20)  NOT NULL,
    read_at      TIMESTAMPTZ,
    created_at   TIMESTAMPTZ  NOT NULL
);
CREATE INDEX idx_notifications_user ON notifications (user_id, created_at DESC);

-- Transactional outbox + idempotent consumer tables (see common/messaging)
CREATE TABLE outbox_events (
    id           UUID PRIMARY KEY,
    topic        VARCHAR(200) NOT NULL,
    event_key    VARCHAR(200) NOT NULL,
    event_type   VARCHAR(100),
    payload      TEXT         NOT NULL,
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    published_at TIMESTAMPTZ,
    attempts     INT          NOT NULL DEFAULT 0
);
CREATE INDEX idx_outbox_unpublished ON outbox_events (created_at) WHERE published_at IS NULL;

CREATE TABLE processed_events (
    consumer     VARCHAR(100) NOT NULL,
    event_id     VARCHAR(100) NOT NULL,
    processed_at TIMESTAMPTZ  NOT NULL DEFAULT now(),
    PRIMARY KEY (consumer, event_id)
);
