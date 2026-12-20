# 02 — Idempotent Payments

Demonstrates PostgreSQL-backed API idempotency guaranteeing **at-most-once** payment creation across network retries, concurrent duplicate requests, crashed workers, and tampered payload replays.

See [ADR-005](../wiki/ADR-005-idempotent-payments-strategy.md) for the full architectural rationale.

## Patterns Covered

1. **Atomic Claim (`INSERT ... ON CONFLICT DO NOTHING`):** Claims `(merchant_id, idempotency_key)` without poisoning PostgreSQL transactions (`25P02`) on concurrent collisions.
2. **Canonical SHA-256 Request Fingerprinting (`RequestFingerprintService`):** Key-order-independent JSON canonicalization rejecting payload tampering with `422 Unprocessable Entity`.
3. **Single-Transaction Payment + Completion (`IdempotencyService`):** Commits `payments` insert and `idempotency_records = COMPLETED` atomically so payment creation and cached response can never diverge.
4. **In-Flight Concurrency & Crash Recovery:**
   - Active in-flight duplicates receive `409 Conflict` + `Retry-After: 1`.
   - Expired `IN_PROGRESS` leases (`locked_until <= now`) are atomically reclaimed under `FOR UPDATE`.
   - Transient failures roll back and release the `IN_PROGRESS` claim so retries succeed cleanly.
5. **TTL Expiration Sweeper (`IdempotencyCleanupJob`):** Purges expired idempotency keys using `idx_idempotency_expires_at`.

## Running Tests

```bash
# Full module suite (unit + real PostgreSQL 16 Testcontainers tests)
./gradlew :02-idempotent-payments:test

# Unit tests only (no Docker required)
./gradlew :02-idempotent-payments:test --tests '*RequestFingerprintServiceTest'
```
