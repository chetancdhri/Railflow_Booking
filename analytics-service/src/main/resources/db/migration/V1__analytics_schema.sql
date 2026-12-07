CREATE TABLE booking_facts (
    booking_id    UUID PRIMARY KEY,
    pnr           VARCHAR(10),
    user_id       UUID,
    train_run_id  BIGINT,
    train_number  VARCHAR(10),
    train_name    VARCHAR(100),
    journey_date  DATE,
    from_station  VARCHAR(10),
    to_station    VARCHAR(10),
    coach_type    VARCHAR(10),
    seats         INT            NOT NULL DEFAULT 0,
    amount        NUMERIC(12, 2) NOT NULL DEFAULT 0,
    refund_amount NUMERIC(12, 2) NOT NULL DEFAULT 0,
    status        VARCHAR(20)    NOT NULL,
    status_rank   INT            NOT NULL,
    created_at    TIMESTAMPTZ    NOT NULL,
    confirmed_at  TIMESTAMPTZ,
    cancelled_at  TIMESTAMPTZ,
    updated_at    TIMESTAMPTZ    NOT NULL
);
CREATE INDEX idx_facts_created ON booking_facts (created_at);
CREATE INDEX idx_facts_route ON booking_facts (from_station, to_station);
CREATE INDEX idx_facts_train ON booking_facts (train_number);

CREATE TABLE payment_daily (
    day        DATE           NOT NULL,
    event_type VARCHAR(30)    NOT NULL,
    events     BIGINT         NOT NULL,
    amount     NUMERIC(14, 2) NOT NULL,
    PRIMARY KEY (day, event_type)
);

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
