CREATE TABLE accounts (
    id                UUID PRIMARY KEY,
    owner_id          VARCHAR(64) NOT NULL,
    balance_minor     BIGINT      NOT NULL CHECK (balance_minor >= 0),
    daily_limit_minor BIGINT      NOT NULL DEFAULT 1000000 CHECK (daily_limit_minor >= 0),
    currency          VARCHAR(3)  NOT NULL CHECK (char_length(currency) = 3),
    version           BIGINT      NOT NULL DEFAULT 0,
    created_at        TIMESTAMPTZ NOT NULL,
    updated_at        TIMESTAMPTZ NOT NULL
);

CREATE INDEX idx_accounts_owner_id ON accounts (owner_id);

CREATE TABLE account_transfers (
    id              UUID PRIMARY KEY,
    from_account_id UUID        NOT NULL REFERENCES accounts (id),
    to_account_id   UUID        NOT NULL REFERENCES accounts (id),
    amount_minor    BIGINT      NOT NULL CHECK (amount_minor > 0),
    currency        VARCHAR(3)  NOT NULL CHECK (char_length(currency) = 3),
    strategy        VARCHAR(32) NOT NULL,
    created_at      TIMESTAMPTZ NOT NULL,
    CONSTRAINT chk_different_accounts CHECK (from_account_id <> to_account_id)
);

CREATE INDEX idx_account_transfers_from ON account_transfers (from_account_id);
CREATE INDEX idx_account_transfers_to ON account_transfers (to_account_id);

CREATE TABLE payout_jobs (
    id         UUID PRIMARY KEY,
    status     VARCHAR(24) NOT NULL CHECK (status IN ('PENDING', 'PROCESSING', 'COMPLETED', 'FAILED')),
    payload    TEXT        NOT NULL,
    worker_id  VARCHAR(64),
    attempts   INT         NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL
);

-- Partial index keeps FOR UPDATE SKIP LOCKED worker polling fast even as COMPLETED rows accumulate
CREATE INDEX idx_payout_jobs_pending_fifo
    ON payout_jobs (created_at ASC, id ASC)
    WHERE status = 'PENDING';
