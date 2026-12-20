CREATE TABLE internal_ledger_settlements (
    id              UUID PRIMARY KEY,
    external_ref    VARCHAR(128) NOT NULL UNIQUE,
    psp_name        VARCHAR(64)  NOT NULL,
    amount_minor    BIGINT       NOT NULL CHECK (amount_minor > 0),
    currency        VARCHAR(3)   NOT NULL CHECK (char_length(currency) = 3),
    settlement_date DATE         NOT NULL,
    created_at      TIMESTAMPTZ  NOT NULL
);

CREATE INDEX idx_internal_settlements_psp_date
    ON internal_ledger_settlements (psp_name, settlement_date);

CREATE TABLE reconciliation_runs (
    id                 UUID PRIMARY KEY,
    psp_name           VARCHAR(64) NOT NULL,
    settlement_date    DATE        NOT NULL,
    file_checksum      VARCHAR(64) NOT NULL UNIQUE CHECK (char_length(file_checksum) = 64),
    format             VARCHAR(16) NOT NULL CHECK (format IN ('CSV', 'JSONL')),
    status             VARCHAR(24) NOT NULL CHECK (status IN ('RUNNING', 'COMPLETED', 'FAILED')),
    total_psp_rows     INT         NOT NULL DEFAULT 0,
    matched_count      INT         NOT NULL DEFAULT 0,
    discrepancy_count  INT         NOT NULL DEFAULT 0,
    net_variance_minor BIGINT      NOT NULL DEFAULT 0,
    started_at         TIMESTAMPTZ NOT NULL,
    completed_at       TIMESTAMPTZ
);

CREATE TABLE psp_settlement_staging (
    id           UUID PRIMARY KEY,
    run_id       UUID         NOT NULL REFERENCES reconciliation_runs (id) ON DELETE CASCADE,
    line_number  INT          NOT NULL,
    external_ref VARCHAR(128) NOT NULL,
    amount_minor BIGINT       NOT NULL,
    currency     VARCHAR(3)   NOT NULL CHECK (char_length(currency) = 3),
    settled_at   TIMESTAMPTZ  NOT NULL
);

CREATE INDEX idx_psp_staging_run_ref ON psp_settlement_staging (run_id, external_ref);

CREATE TABLE reconciliation_discrepancies (
    id                  UUID PRIMARY KEY,
    run_id              UUID         NOT NULL REFERENCES reconciliation_runs (id),
    external_ref        VARCHAR(128) NOT NULL,
    discrepancy_type    VARCHAR(32)  NOT NULL CHECK (
        discrepancy_type IN (
            'MISSING_IN_LEDGER',
            'MISSING_IN_PSP',
            'AMOUNT_MISMATCH',
            'CURRENCY_MISMATCH',
            'DUPLICATE_SETTLEMENT'
        )
    ),
    ledger_amount_minor BIGINT,
    psp_amount_minor    BIGINT,
    ledger_currency     VARCHAR(3),
    psp_currency        VARCHAR(3),
    details             VARCHAR(500) NOT NULL,
    resolved            BOOLEAN      NOT NULL DEFAULT FALSE,
    created_at          TIMESTAMPTZ  NOT NULL
);

CREATE INDEX idx_recon_discrepancies_run_type
    ON reconciliation_discrepancies (run_id, discrepancy_type);
