CREATE TABLE outbox_payments (
    id           UUID PRIMARY KEY,
    merchant_id  VARCHAR(64) NOT NULL,
    amount_minor BIGINT      NOT NULL CHECK (amount_minor > 0),
    currency     VARCHAR(3)  NOT NULL CHECK (char_length(currency) = 3),
    status       VARCHAR(24) NOT NULL CHECK (status IN ('CAPTURED')),
    created_at   TIMESTAMPTZ NOT NULL
);

CREATE TABLE outbox_events (
    id              UUID PRIMARY KEY,
    aggregate_type  VARCHAR(64)  NOT NULL,
    aggregate_id    VARCHAR(64)  NOT NULL,
    event_type      VARCHAR(64)  NOT NULL,
    topic           VARCHAR(128) NOT NULL,
    payload         TEXT         NOT NULL,
    status          VARCHAR(24)  NOT NULL CHECK (status IN ('PENDING', 'PUBLISHED', 'DEAD_LETTER')),
    attempts        INT          NOT NULL DEFAULT 0,
    last_error      TEXT,
    next_attempt_at TIMESTAMPTZ  NOT NULL,
    created_at      TIMESTAMPTZ  NOT NULL,
    published_at    TIMESTAMPTZ
);

-- Partial index keeps FOR UPDATE SKIP LOCKED relay queries O(pending) even with millions of PUBLISHED rows
CREATE INDEX idx_outbox_events_pending_poll
    ON outbox_events (next_attempt_at ASC, created_at ASC, id ASC)
    WHERE status = 'PENDING';

CREATE TABLE processed_events (
    event_id       UUID        NOT NULL,
    consumer_group VARCHAR(64) NOT NULL,
    processed_at   TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (event_id, consumer_group)
);

CREATE TABLE payment_notifications (
    id          UUID PRIMARY KEY,
    event_id    UUID         NOT NULL UNIQUE,
    payment_id  UUID         NOT NULL,
    merchant_id VARCHAR(64)  NOT NULL,
    message     VARCHAR(255) NOT NULL,
    created_at  TIMESTAMPTZ  NOT NULL
);
