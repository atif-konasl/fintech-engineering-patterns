# 01 — Concurrency & Database Locking

Demonstrates how concurrent financial writes fail without proper concurrency control—and compares production PostgreSQL + Hibernate/JPA locking patterns under real multi-threaded contention.

See [ADR-004](../wiki/ADR-004-concurrency-locking-strategy.md) for the full design rationale and Hibernate/PostgreSQL gotchas.

## Patterns Covered

1. **Naive Read-Modify-Write Anti-Pattern (`NaiveAccountService`):** Reproduces silent lost updates when overlapping transactions read the same balance and write back without locking or version checks.
2. **Pessimistic Row Locking (`PessimisticAccountService`):**
   - `@Lock(LockModeType.PESSIMISTIC_WRITE)` (`SELECT ... FOR UPDATE`).
   - Transaction-scoped PostgreSQL `SET LOCAL lock_timeout` (unlike JPA `@QueryHint`, which Postgres ignores for positive timeouts).
   - Deterministic `ORDER BY id ASC` lock acquisition eliminating `A -> B` / `B -> A` deadlocks (`40P01`).
3. **Optimistic Locking (`OptimisticAccountService`):**
   - `@Version` column with retry loop strictly **outside** `@Transactional` via `TransactionTemplate(PROPAGATION_REQUIRES_NEW)` + exponential backoff with jitter.
4. **HTTP Optimistic Concurrency (`AccountController`):**
   - Exposes `@Version` as `ETag` and enforces `If-Match` (`428 Precondition Required` when omitted, `412 Precondition Failed` on stale updates).
5. **Non-Blocking Work Queue (`PayoutJobWorker`):**
   - Native PostgreSQL `FOR UPDATE SKIP LOCKED` backed by a partial index on `WHERE status = 'PENDING'`.

## Running Tests

```bash
# Full module suite (unit + real PostgreSQL 16 Testcontainers concurrency tests)
./gradlew :01-concurrency-locking:test

# Unit tests only (no Docker required)
./gradlew :01-concurrency-locking:test --tests '*AccountEntityTest'
```
