CREATE TABLE payments (
    id                  UUID PRIMARY KEY,
    booking_id          UUID           NOT NULL UNIQUE,
    user_id             UUID           NOT NULL,
    user_email          VARCHAR(254)   NOT NULL,
    pnr                 VARCHAR(10)    NOT NULL,
    amount              NUMERIC(12, 2) NOT NULL CHECK (amount >= 0),
    currency            VARCHAR(3)     NOT NULL,
    status              VARCHAR(20)    NOT NULL,
    provider            VARCHAR(20)    NOT NULL,
    provider_order_id   VARCHAR(64) UNIQUE,
    provider_payment_id VARCHAR(64) UNIQUE,
    refunded_amount     NUMERIC(12, 2) NOT NULL DEFAULT 0,
    refund_reference    VARCHAR(64),
    failure_reason      VARCHAR(200),
    hold_expires_at     TIMESTAMPTZ,
    created_at          TIMESTAMPTZ    NOT NULL,
    updated_at          TIMESTAMPTZ    NOT NULL,
    version             BIGINT         NOT NULL DEFAULT 0
);
CREATE INDEX idx_payments_status ON payments (status, created_at DESC);
CREATE INDEX idx_payments_user ON payments (user_id);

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
