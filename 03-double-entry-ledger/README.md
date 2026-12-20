# 03 — Double-Entry Accounting Ledger

Demonstrates an append-only, immutable double-entry ledger enforced simultaneously by domain validation, Hibernate `@Immutable`, and PostgreSQL triggers.

See [ADR-006](../wiki/ADR-006-double-entry-ledger-design.md) for the full design rationale.

## Patterns Covered

1. **Append-Only Schema & `@Immutable` Entities:** `ledger_accounts`, `journal_entries`, and `postings` with `updatable = false` and Hibernate `@Immutable` (zero dirty-checking overhead).
2. **PostgreSQL Immutability Triggers:** `BEFORE UPDATE OR DELETE` triggers block any row mutation even via raw SQL.
3. **Commit-Time Balance Enforcement (`DEFERRABLE INITIALLY DEFERRED`):** PostgreSQL constraint trigger validates `COUNT >= 2` and `SUM(DEBIT) == SUM(CREDIT)` per currency at `COMMIT`, preventing unbalanced entries even if application code is bypassed.
4. **Reversals Instead of Edits:** `reverseJournalEntry` posts equal-and-opposite legs linked by `reverses_entry_id UNIQUE` (preventing double reversals).
5. **Accounting Normal Balances & Historical Reconstruction:** Debit-normal (`ASSET`, `EXPENSE`) vs. credit-normal (`LIABILITY`, `EQUITY`, `REVENUE`) balance calculation, point-in-time `asOf` queries, and global trial balance verification.

## Running Tests

```bash
# Full module suite (unit + real PostgreSQL 16 trigger & concurrency tests)
./gradlew :03-double-entry-ledger:test

# Unit tests only (no Docker required)
./gradlew :03-double-entry-ledger:test --tests '*LedgerAccountingTest'
```
