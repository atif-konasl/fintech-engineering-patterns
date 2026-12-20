CREATE TABLE ledger_accounts (
    id           UUID PRIMARY KEY,
    code         VARCHAR(64)  NOT NULL UNIQUE,
    name         VARCHAR(128) NOT NULL,
    account_type VARCHAR(24)  NOT NULL CHECK (account_type IN ('ASSET', 'LIABILITY', 'EQUITY', 'REVENUE', 'EXPENSE')),
    currency     VARCHAR(3)   NOT NULL CHECK (char_length(currency) = 3),
    created_at   TIMESTAMPTZ  NOT NULL
);

CREATE TABLE journal_entries (
    id                UUID PRIMARY KEY,
    external_ref      VARCHAR(128) NOT NULL UNIQUE,
    description       VARCHAR(255) NOT NULL,
    reverses_entry_id UUID UNIQUE REFERENCES journal_entries (id),
    posted_at         TIMESTAMPTZ  NOT NULL
);

CREATE TABLE postings (
    id               UUID PRIMARY KEY,
    journal_entry_id UUID        NOT NULL REFERENCES journal_entries (id),
    account_id       UUID        NOT NULL REFERENCES ledger_accounts (id),
    direction        VARCHAR(6)  NOT NULL CHECK (direction IN ('DEBIT', 'CREDIT')),
    amount_minor     BIGINT      NOT NULL CHECK (amount_minor > 0),
    currency         VARCHAR(3)  NOT NULL CHECK (char_length(currency) = 3),
    created_at       TIMESTAMPTZ NOT NULL
);

CREATE INDEX idx_postings_journal_entry_id ON postings (journal_entry_id);
CREATE INDEX idx_postings_account_created ON postings (account_id, created_at ASC);
CREATE INDEX idx_postings_currency_direction ON postings (currency, direction);

-- 1. Immutability trigger: ledger rows can NEVER be updated or deleted; corrections require a reversing entry.
CREATE OR REPLACE FUNCTION prevent_ledger_mutation()
RETURNS TRIGGER AS $$
BEGIN
    RAISE EXCEPTION 'Ledger table % is strictly immutable; post a reversing journal entry instead', TG_TABLE_NAME
        USING ERRCODE = '55000';
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_journal_entries_immutable
    BEFORE UPDATE OR DELETE ON journal_entries
    FOR EACH ROW EXECUTE FUNCTION prevent_ledger_mutation();

CREATE TRIGGER trg_postings_immutable
    BEFORE UPDATE OR DELETE ON postings
    FOR EACH ROW EXECUTE FUNCTION prevent_ledger_mutation();

-- 2. Currency consistency trigger: every posting currency must match its target ledger account currency.
CREATE OR REPLACE FUNCTION enforce_posting_account_currency()
RETURNS TRIGGER AS $$
DECLARE
    acct_currency VARCHAR(3);
BEGIN
    SELECT currency INTO acct_currency FROM ledger_accounts WHERE id = NEW.account_id;
    IF acct_currency IS NULL THEN
        RAISE EXCEPTION 'Ledger account % not found', NEW.account_id;
    END IF;
    IF acct_currency <> NEW.currency THEN
        RAISE EXCEPTION 'Currency mismatch: posting currency % does not match account % currency %',
            NEW.currency, NEW.account_id, acct_currency
            USING ERRCODE = '22023';
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_postings_match_account_currency
    BEFORE INSERT ON postings
    FOR EACH ROW EXECUTE FUNCTION enforce_posting_account_currency();

-- 3. Deferred double-entry balance invariant: validated at COMMIT time so multi-leg inserts succeed atomically,
--    while any unbalanced journal entry (even bypassing application code) is aborted by PostgreSQL.
CREATE OR REPLACE FUNCTION enforce_balanced_journal()
RETURNS TRIGGER AS $$
DECLARE
    posting_count BIGINT;
    unbalanced_currency VARCHAR(3);
    debit_sum BIGINT;
    credit_sum BIGINT;
BEGIN
    SELECT COUNT(*) INTO posting_count
    FROM postings
    WHERE journal_entry_id = NEW.journal_entry_id;

    IF posting_count < 2 THEN
        RAISE EXCEPTION 'Journal entry % must have at least 2 postings (found %)',
            NEW.journal_entry_id, posting_count
            USING ERRCODE = '23514';
    END IF;

    SELECT
        p.currency,
        COALESCE(SUM(CASE WHEN p.direction = 'DEBIT' THEN p.amount_minor ELSE 0 END), 0),
        COALESCE(SUM(CASE WHEN p.direction = 'CREDIT' THEN p.amount_minor ELSE 0 END), 0)
    INTO unbalanced_currency, debit_sum, credit_sum
    FROM postings p
    WHERE p.journal_entry_id = NEW.journal_entry_id
    GROUP BY p.currency
    HAVING COALESCE(SUM(CASE WHEN p.direction = 'DEBIT' THEN p.amount_minor ELSE 0 END), 0)
        <> COALESCE(SUM(CASE WHEN p.direction = 'CREDIT' THEN p.amount_minor ELSE 0 END), 0)
    LIMIT 1;

    IF FOUND THEN
        RAISE EXCEPTION 'Unbalanced journal entry % for currency %: debits=% != credits=%',
            NEW.journal_entry_id, unbalanced_currency, debit_sum, credit_sum
            USING ERRCODE = '23514';
    END IF;

    RETURN NULL;
END;
$$ LANGUAGE plpgsql;

CREATE CONSTRAINT TRIGGER trg_postings_balanced_journal
    AFTER INSERT ON postings
    DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW EXECUTE FUNCTION enforce_balanced_journal();
