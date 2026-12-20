CREATE TABLE idempotency_records (
    id              UUID PRIMARY KEY,
    merchant_id     VARCHAR(64)  NOT NULL,
    idempotency_key VARCHAR(128) NOT NULL,
    request_hash    VARCHAR(64)  NOT NULL CHECK (char_length(request_hash) = 64),
    status          VARCHAR(24)  NOT NULL CHECK (status IN ('IN_PROGRESS', 'COMPLETED')),
    response_status INT,
    response_body   TEXT,
    locked_until    TIMESTAMPTZ  NOT NULL,
    expires_at      TIMESTAMPTZ  NOT NULL,
    created_at      TIMESTAMPTZ  NOT NULL,
    updated_at      TIMESTAMPTZ  NOT NULL,
    CONSTRAINT uq_idempotency_merchant_key UNIQUE (merchant_id, idempotency_key)
);

CREATE INDEX idx_idempotency_expires_at ON idempotency_records (expires_at);

CREATE TABLE payments (
    id                  UUID PRIMARY KEY,
    merchant_id         VARCHAR(64)  NOT NULL,
    idempotency_key     VARCHAR(128) NOT NULL,
    source_account      VARCHAR(64)  NOT NULL,
    destination_account VARCHAR(64)  NOT NULL,
    amount_minor        BIGINT       NOT NULL CHECK (amount_minor > 0),
    currency            VARCHAR(3)   NOT NULL CHECK (char_length(currency) = 3),
    status              VARCHAR(24)  NOT NULL CHECK (status IN ('CAPTURED', 'FAILED')),
    created_at          TIMESTAMPTZ  NOT NULL,
    CONSTRAINT uq_payments_merchant_key UNIQUE (merchant_id, idempotency_key)
);

CREATE INDEX idx_payments_merchant_created ON payments (merchant_id, created_at DESC);
