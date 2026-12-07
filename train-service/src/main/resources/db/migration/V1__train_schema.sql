CREATE TABLE stations (
    id   BIGSERIAL PRIMARY KEY,
    code VARCHAR(10)  NOT NULL UNIQUE,
    name VARCHAR(100) NOT NULL,
    city VARCHAR(60)  NOT NULL
);

CREATE TABLE trains (
    id             BIGSERIAL PRIMARY KEY,
    number         VARCHAR(10)  NOT NULL UNIQUE,
    name           VARCHAR(100) NOT NULL,
    train_type     VARCHAR(30)  NOT NULL,
    departure_time TIME         NOT NULL,
    active         BOOLEAN      NOT NULL DEFAULT TRUE
);

CREATE TABLE train_coaches (
    id         BIGSERIAL PRIMARY KEY,
    train_id   BIGINT      NOT NULL REFERENCES trains (id) ON DELETE CASCADE,
    coach_code VARCHAR(5)  NOT NULL,
    coach_type VARCHAR(10) NOT NULL,
    seat_count INT         NOT NULL CHECK (seat_count > 0),
    UNIQUE (train_id, coach_code)
);

CREATE TABLE route_stops (
    id                   BIGSERIAL PRIMARY KEY,
    train_id             BIGINT NOT NULL REFERENCES trains (id) ON DELETE CASCADE,
    station_id           BIGINT NOT NULL REFERENCES stations (id),
    stop_sequence        INT    NOT NULL,
    arrival_offset_min   INT,
    departure_offset_min INT,
    distance_km          INT    NOT NULL,
    UNIQUE (train_id, stop_sequence),
    UNIQUE (train_id, station_id)
);
CREATE INDEX idx_route_stops_station ON route_stops (station_id, train_id, stop_sequence);

CREATE TABLE train_runs (
    id            BIGSERIAL PRIMARY KEY,
    train_id      BIGINT      NOT NULL REFERENCES trains (id),
    run_date      DATE        NOT NULL,
    status        VARCHAR(20) NOT NULL DEFAULT 'SCHEDULED',
    delay_minutes INT         NOT NULL DEFAULT 0,
    updated_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    version       BIGINT      NOT NULL DEFAULT 0,
    UNIQUE (train_id, run_date)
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
