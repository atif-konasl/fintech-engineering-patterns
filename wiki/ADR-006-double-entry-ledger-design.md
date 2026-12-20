# ADR-006: Immutable Double-Entry Accounting Ledger (`03-double-entry-ledger`)

- **Status:** Accepted
- **Date:** 2026-12-20
- **Module:** `03-double-entry-ledger`

## Context

Updating a single `balance` column in place provides no audit trail, cannot explain *why* money moved, cannot represent multi-leg splits (e.g., gross payment → merchant net + platform fee), and breaks down under regulatory audit or point-in-time reconciliation. Financial cores instead use an append-only **double-entry ledger** where every monetary movement is recorded as a balanced journal entry whose debits equal its credits.

## Decisions

### 1. Three-Table Immutable Schema (`ledger_accounts`, `journal_entries`, `postings`)
- **`ledger_accounts`**: Chart of accounts classified by standard accounting `account_type` (`ASSET`, `LIABILITY`, `EQUITY`, `REVENUE`, `EXPENSE`) and locked to a single ISO-4217 currency.
- **`journal_entries`**: Atomic business event header carrying a unique `external_ref` (preventing duplicate posting of the same business transaction) and optional `reverses_entry_id UNIQUE` foreign key.
- **`postings`**: Append-only legs (`DEBIT` or `CREDIT`, strictly positive `amount_minor > 0`).

### 2. Dual-Layer Immutability (`@Immutable` + PostgreSQL Triggers)
- **Hibernate layer:** Annotate `LedgerAccountEntity`, `JournalEntryEntity`, and `PostingEntity` with `@org.hibernate.annotations.Immutable` and `val` properties with `updatable = false`. Hibernate skips dirty-checking these entities (saving memory/CPU) and ignores in-memory mutations.
- **Database layer:** `BEFORE UPDATE OR DELETE` PostgreSQL triggers (`trg_journal_entries_immutable`, `trg_postings_immutable`) raise an exception even if someone executes raw SQL or a misconfigured admin script.

### 3. Deferred Commit-Time Double-Entry Validation (`DEFERRABLE INITIALLY DEFERRED`)
- **Problem:** A journal entry inserts 2 or more rows into `postings` sequentially inside one transaction. An immediate `AFTER INSERT` trigger would fail after row #1 because debits and credits cannot match until the final leg is inserted.
- **Decision:** Use a PostgreSQL **`CREATE CONSTRAINT TRIGGER ... AFTER INSERT ON postings DEFERRABLE INITIALLY DEFERRED FOR EACH ROW`** (`trg_postings_balanced_journal`). PostgreSQL defers checking `COUNT(*) >= 2` and `SUM(DEBIT) == SUM(CREDIT)` (grouped by currency) until `COMMIT` time, using SQLSTATE `23514` (`check_violation`) so Spring translates violations into `DataIntegrityViolationException`.
- **Bonus Currency Guard:** A `BEFORE INSERT` trigger (`trg_postings_match_account_currency`) prevents posting `EUR` legs into a `USD` ledger account.

### 4. Reversals Instead of Mutations
- **Decision:** To undo a posted entry (refund, chargeback, operational mistake), `LedgerService.reverseJournalEntry` appends a **new** `journal_entries` row pointing to `reverses_entry_id = original.id` with flipped `DEBIT <-> CREDIT` postings.
- The `UNIQUE` constraint on `reverses_entry_id` guarantees at-most-once full reversal even under concurrent reversal calls.

### 5. Normal-Balance Sign Conventions & Point-in-Time Reconstruction
- **Sign rules (`AccountType.normalBalance`):**
  - `ASSET`, `EXPENSE` (debit-normal): `SUM(DEBIT) - SUM(CREDIT)`
  - `LIABILITY`, `EQUITY`, `REVENUE` (credit-normal): `SUM(CREDIT) - SUM(DEBIT)`
- **Point-in-time queries:** Indexing `postings (account_id, created_at ASC)` lets `getAccountBalance(accountId, asOf)` reconstruct an exact historical balance at any past timestamp without snapshotting.

## Alternatives Considered

- **Storing signed amounts (`+100` / `-100`) instead of `DEBIT`/`CREDIT`:** Simpler to sum, but obscures standard accounting semantics (whether a positive number on a `LIABILITY` account represents funds owed or overdrawn) and complicates financial reporting/audits.
- **Materialized/cached balance column updated on every posting:** Improves read latency at very high posting volumes (millions of rows per hot account) at the cost of row-lock contention on the balance row. In production, read scaling is layered on top via periodic balance checkpoints/snapshots while keeping the immutable `postings` log as the single source of truth.

## Verification

Verified in `LedgerAccountingTest` and `DoubleEntryLedgerIntegrationTest`:
- 3-leg payment capture (`gross = merchant net + fee`) balances cleanly across normal-balance rules and global trial balance.
- Bypassing `JournalValidator` to insert unbalanced postings is aborted by PostgreSQL's `DEFERRABLE` trigger at `COMMIT`.
- Direct JDBC `UPDATE` and `DELETE` on `journal_entries` and `postings` are rejected by PostgreSQL immutability triggers.
- Posting a mismatched currency to an account is blocked at the database layer.
- Reversals zero out net balances and reject double-reversal attempts.
- Historical `asOf` balance reconstruction and 30-thread concurrent multi-leg trial balance conservation pass.
