CREATE EXTENSION IF NOT EXISTS btree_gist;

CREATE TABLE bookings (
    id              UUID PRIMARY KEY,
    pnr             VARCHAR(10)    NOT NULL UNIQUE,
    user_id         UUID           NOT NULL,
    user_email      VARCHAR(254)   NOT NULL,
    idempotency_key VARCHAR(64)    NOT NULL,
    train_run_id    BIGINT         NOT NULL,
    train_number    VARCHAR(10)    NOT NULL,
    train_name      VARCHAR(100)   NOT NULL,
    journey_date    DATE           NOT NULL,
    departure_time  TIMESTAMP      NOT NULL,
    arrival_time    TIMESTAMP      NOT NULL,
    from_station    VARCHAR(10)    NOT NULL,
    to_station      VARCHAR(10)    NOT NULL,
    from_idx        INT            NOT NULL,
    to_idx          INT            NOT NULL,
    coach_type      VARCHAR(10)    NOT NULL,
    status          VARCHAR(20)    NOT NULL,
    total_amount    NUMERIC(12, 2) NOT NULL,
    refund_amount   NUMERIC(12, 2) NOT NULL DEFAULT 0,
    refund_status   VARCHAR(20)    NOT NULL DEFAULT 'NONE',
    lock_token      VARCHAR(64)    NOT NULL,
    hold_expires_at TIMESTAMPTZ    NOT NULL,
    status_reason   VARCHAR(200),
    created_at      TIMESTAMPTZ    NOT NULL,
    updated_at      TIMESTAMPTZ    NOT NULL,
    version         BIGINT         NOT NULL DEFAULT 0,
    CONSTRAINT uq_booking_idempotency UNIQUE (user_id, idempotency_key),
    CONSTRAINT ck_segment CHECK (from_idx < to_idx)
);
CREATE INDEX idx_bookings_user ON bookings (user_id, created_at DESC);
CREATE INDEX idx_bookings_run_status ON bookings (train_run_id, status);
CREATE INDEX idx_bookings_pending_expiry ON bookings (hold_expires_at) WHERE status = 'PENDING_PAYMENT';

CREATE TABLE booking_passengers (
    id         BIGSERIAL PRIMARY KEY,
    booking_id UUID         NOT NULL REFERENCES bookings (id) ON DELETE CASCADE,
    name       VARCHAR(100) NOT NULL,
    age        INT          NOT NULL,
    gender     VARCHAR(10)  NOT NULL,
    seat       VARCHAR(10)  NOT NULL
);
CREATE INDEX idx_passengers_booking ON booking_passengers (booking_id);

-- Committed inventory. The EXCLUDE constraint makes double booking impossible at the storage layer:
-- no two ACTIVE rows may share (run, seat) with overlapping [from_idx, to_idx) ranges.
CREATE TABLE seat_allocations (
    id           BIGSERIAL PRIMARY KEY,
    train_run_id BIGINT      NOT NULL,
    seat         VARCHAR(10) NOT NULL,
    from_idx     INT         NOT NULL,
    to_idx       INT         NOT NULL,
    booking_id   UUID        NOT NULL REFERENCES bookings (id),
    active       BOOLEAN     NOT NULL DEFAULT TRUE,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT ck_alloc_segment CHECK (from_idx < to_idx),
    CONSTRAINT ex_no_double_booking EXCLUDE USING gist (
        train_run_id WITH =,
        seat WITH =,
        int4range(from_idx, to_idx) WITH &&
    ) WHERE (active)
);
CREATE INDEX idx_alloc_run_active ON seat_allocations (train_run_id) WHERE active;
CREATE INDEX idx_alloc_booking ON seat_allocations (booking_id);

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
