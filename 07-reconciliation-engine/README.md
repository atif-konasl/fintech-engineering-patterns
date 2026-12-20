# 07 — Streaming Reconciliation Engine

Demonstrates a constant-memory FinTech reconciliation engine matching internal ledger settlements against external PSP CSV and JSONL settlement files using SHA-256 idempotency, chunked JDBC batch staging, and set-based PostgreSQL break classification.

See [ADR-010](../wiki/ADR-010-streaming-reconciliation-engine.md) for the full architectural rationale.

## Patterns Covered

1. **O(1)-Memory Streaming Parsers (`SettlementFileParser`):** Lazy Kotlin `Sequence` parsing for both CSV and JSONL files.
2. **Idempotent File Uploads:** SHA-256 `file_checksum` (`DigestInputStream`) prevents duplicate reconciliation runs when the same settlement file is re-uploaded.
3. **Chunked JDBC Staging + Set-Based SQL Matching (`ReconciliationEngineService`):** Bulk-inserts 1,000-row batches into `psp_settlement_staging` and classifies all 5 break categories in PostgreSQL (`MISSING_IN_LEDGER`, `MISSING_IN_PSP`, `AMOUNT_MISMATCH`, `CURRENCY_MISMATCH`, `DUPLICATE_SETTLEMENT`), then purges staging rows cleanly.
4. **FinOps Break Resolution API (`ReconciliationController`):** Upload settlement stream, inspect summary metrics + `netVarianceMinor`, and resolve breaks.

## Running Tests

```bash
# Full module suite (unit + real PostgreSQL 16 Testcontainers tests)
./gradlew :07-reconciliation-engine:test

# Unit tests only (includes 50k-row streaming parser test, no Docker required)
./gradlew :07-reconciliation-engine:test --tests '*SettlementFileParserAndClassifierTest'
```
