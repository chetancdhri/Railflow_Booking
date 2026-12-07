-- Waitlist & RAC
ALTER TABLE booking_passengers ALTER COLUMN seat DROP NOT NULL;
ALTER TABLE booking_passengers ADD COLUMN status VARCHAR(10) NOT NULL DEFAULT 'CNF';
ALTER TABLE booking_passengers ADD COLUMN booking_status VARCHAR(20);

CREATE TABLE waitlist_entries (
    seq          BIGSERIAL PRIMARY KEY,           -- global FIFO order
    train_run_id BIGINT      NOT NULL,
    coach_type   VARCHAR(10) NOT NULL,
    from_idx     INT         NOT NULL,
    to_idx       INT         NOT NULL,
    booking_id   UUID        NOT NULL REFERENCES bookings (id),
    passenger_id BIGINT      NOT NULL REFERENCES booking_passengers (id),
    kind         VARCHAR(5)  NOT NULL,            -- RAC | WL
    active       BOOLEAN     NOT NULL DEFAULT TRUE,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_waitlist_queue ON waitlist_entries (train_run_id, coach_type, kind, seq) WHERE active;
CREATE INDEX idx_waitlist_booking ON waitlist_entries (booking_id) WHERE active;
