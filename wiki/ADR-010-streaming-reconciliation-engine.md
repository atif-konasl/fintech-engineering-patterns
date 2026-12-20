# ADR-010: Streaming Settlement Reconciliation Engine (`07-reconciliation-engine`)

- **Status:** Accepted
- **Date:** 2026-12-20
- **Module:** `07-reconciliation-engine`

## Context

Payment companies must reconcile their internal ledger against daily/hourly settlement reports delivered by PSPs (Stripe, Adyen, Checkout.com) and card schemes. Settlement files routinely contain hundreds of thousands of rows. Naive implementations that read entire files into JVM `List`s and issue per-row JPA `findByExternalRef()` lookups suffer from `OutOfMemoryError`, N+1 query explosions, and duplicate discrepancy creation when ops re-uploads the same file.

## Decisions

### 1. O(1)-Heap Streaming Ingestion + SHA-256 Idempotency (`ReconciliationEngineService`)
- **Decision:** Stream the uploaded HTTP/file `InputStream` through a `DigestInputStream(SHA-256)` into a temporary file using an 8 KB buffer, keeping JVM heap usage constant regardless of file size.
- **Idempotency:** Query `reconciliation_runs.file_checksum` (`UNIQUE`) before staging. Re-uploading an identical settlement file returns the existing completed report (`replayedExistingRun = true`) instead of duplicating runs or breaks.
- **Format Support:** Lazy Kotlin `Sequence<PspSettlementRow>` parsers (`SettlementFileParser`) support both **CSV** and **JSONL** without materializing rows in memory.

### 2. Chunked JDBC Batch Staging + Set-Based SQL Matching
- **Decision:** Stage parsed rows into `psp_settlement_staging` in 1,000-row chunks via `JdbcTemplate.batchUpdate(...)` (bypassing Hibernate's entity lifecycle overhead for bulk ingestion).
- **Set-Based SQL Classification:** Execute indexed PostgreSQL CTE / `LEFT JOIN` / `GROUP BY` queries to classify all 5 canonical FinTech break types in bulk:
  1. `DUPLICATE_SETTLEMENT` — `external_ref` appears `> 1` time in the PSP file.
  2. `MISSING_IN_LEDGER` — Settled by PSP, absent from internal ledger.
  3. `MISSING_IN_PSP` — Recorded in internal ledger for `(psp_name, settlement_date)`, absent from PSP payout (often timing cutoff or dropped settlement).
  4. `CURRENCY_MISMATCH` — Present in both, currencies differ.
  5. `AMOUNT_MISMATCH` — Present in both with same currency, minor-unit amounts differ (e.g., 1-cent FX/fee rounding drift).
- **Cleanup:** Purge `psp_settlement_staging WHERE run_id = ?` inside the same transaction once discrepancies and summary metrics (`matched_count`, `discrepancy_count`, `net_variance_minor`) are committed.

### 3. Treasury-Actionable Metrics & Break Resolution Workflow
- **Decision:** Persist `net_variance_minor` (signed difference `PSP - Ledger` across same-currency breaks) and expose `POST /api/v1/reconciliation/discrepancies/{id}/resolve` so FinOps teams can track and close breaks systematically.

## Alternatives Considered

- **In-memory HashMap reconciliation:** Fast for small files (<50k rows), but fails with OOM on multi-hundred-MB enterprise settlement files and still requires loading the entire day's internal ledger onto the JVM heap.
- **PostgreSQL `COPY FROM STDIN` (`CopyManager`):** Even faster than JDBC `batchUpdate` (3–5x higher ingest throughput for multi-million-row clearing files). `JdbcTemplate.batchUpdate` with `reWriteBatchedInserts=true` is simpler and database-driver-agnostic for moderate volumes, while `COPY` is the natural drop-in optimization when files exceed ~1M rows.

## Verification

Verified in `SettlementFileParserAndClassifierTest` and `ReconciliationEngineIntegrationTest`:
- Streaming CSV & JSONL parsers + actionable line-number errors on malformed lines.
- 50,000-row piped streaming test validating O(1) lazy sequence consumption.
- All 5 break categories + exact `net_variance_minor` verified both in unit tests and against PostgreSQL 16.
- Duplicate file upload returns the existing run idempotently; staging table is empty post-run; 5,000-row bulk batch detects a single injected 1-cent break cleanly.
