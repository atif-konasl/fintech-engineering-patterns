CREATE TABLE settlement_batches (
    id                   UUID PRIMARY KEY,
    batch_code           VARCHAR(64) NOT NULL UNIQUE,
    status               VARCHAR(24) NOT NULL CHECK (status IN ('OPEN', 'SETTLED', 'FAILED')),
    settled_amount_minor BIGINT      NOT NULL DEFAULT 0 CHECK (settled_amount_minor >= 0),
    currency             VARCHAR(3)  NOT NULL CHECK (char_length(currency) = 3),
    last_fencing_token   BIGINT      NOT NULL DEFAULT 0 CHECK (last_fencing_token >= 0),
    updated_by           VARCHAR(64),
    created_at           TIMESTAMPTZ NOT NULL,
    updated_at           TIMESTAMPTZ NOT NULL
);

CREATE TABLE settlement_audit_log (
    id            UUID PRIMARY KEY,
    batch_id      UUID        NOT NULL REFERENCES settlement_batches (id),
    fencing_token BIGINT      NOT NULL CHECK (fencing_token > 0),
    worker_id     VARCHAR(64) NOT NULL,
    action        VARCHAR(64) NOT NULL,
    created_at    TIMESTAMPTZ NOT NULL,
    CONSTRAINT uq_settlement_audit_batch_token UNIQUE (batch_id, fencing_token)
);

CREATE INDEX idx_settlement_audit_batch ON settlement_audit_log (batch_id, created_at ASC);
