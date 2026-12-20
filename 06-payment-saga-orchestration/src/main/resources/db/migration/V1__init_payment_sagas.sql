CREATE TABLE saga_wallets (
    id              UUID PRIMARY KEY,
    owner_id        VARCHAR(64) NOT NULL,
    available_minor BIGINT      NOT NULL CHECK (available_minor >= 0),
    held_minor      BIGINT      NOT NULL DEFAULT 0 CHECK (held_minor >= 0),
    currency        VARCHAR(3)  NOT NULL CHECK (char_length(currency) = 3),
    version         BIGINT      NOT NULL DEFAULT 0,
    created_at      TIMESTAMPTZ NOT NULL,
    updated_at      TIMESTAMPTZ NOT NULL
);

CREATE TABLE wallet_holds (
    id           UUID PRIMARY KEY,
    payment_id   UUID        NOT NULL UNIQUE,
    wallet_id    UUID        NOT NULL REFERENCES saga_wallets (id),
    amount_minor BIGINT      NOT NULL CHECK (amount_minor > 0),
    currency     VARCHAR(3)  NOT NULL CHECK (char_length(currency) = 3),
    status       VARCHAR(24) NOT NULL CHECK (status IN ('HELD', 'CAPTURED', 'RELEASED')),
    created_at   TIMESTAMPTZ NOT NULL,
    updated_at   TIMESTAMPTZ NOT NULL
);

CREATE TABLE payment_sagas (
    id                 UUID PRIMARY KEY,
    payment_id         UUID        NOT NULL UNIQUE,
    wallet_id          UUID        NOT NULL REFERENCES saga_wallets (id),
    amount_minor       BIGINT      NOT NULL CHECK (amount_minor > 0),
    currency           VARCHAR(3)  NOT NULL CHECK (char_length(currency) = 3),
    state              VARCHAR(32) NOT NULL CHECK (
        state IN (
            'STARTED',
            'FUNDS_RESERVED',
            'FRAUD_APPROVED',
            'PSP_CAPTURED',
            'COMPLETED',
            'COMPENSATING_REFUND_PSP',
            'COMPENSATING_RELEASE_HOLD',
            'FAILED'
        )
    ),
    psp_transaction_id VARCHAR(128),
    failure_reason     VARCHAR(500),
    retry_count        INT         NOT NULL DEFAULT 0,
    next_retry_at      TIMESTAMPTZ NOT NULL,
    version            BIGINT      NOT NULL DEFAULT 0,
    created_at         TIMESTAMPTZ NOT NULL,
    updated_at         TIMESTAMPTZ NOT NULL
);

-- Partial index keeps FOR UPDATE SKIP LOCKED crash-recovery polling strictly scoped to active sagas
CREATE INDEX idx_payment_sagas_recoverable
    ON payment_sagas (next_retry_at ASC, updated_at ASC, id ASC)
    WHERE state NOT IN ('COMPLETED', 'FAILED');

CREATE TABLE saga_step_logs (
    id         UUID PRIMARY KEY,
    saga_id    UUID        NOT NULL REFERENCES payment_sagas (id),
    step_name  VARCHAR(64) NOT NULL,
    from_state VARCHAR(32) NOT NULL,
    to_state   VARCHAR(32) NOT NULL,
    outcome    VARCHAR(24) NOT NULL,
    details    VARCHAR(500),
    created_at TIMESTAMPTZ NOT NULL
);

CREATE INDEX idx_saga_step_logs_saga_id ON saga_step_logs (saga_id, created_at ASC);
