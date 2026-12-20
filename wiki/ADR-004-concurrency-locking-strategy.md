# ADR-004: Concurrency & Database Locking Strategy (`01-concurrency-locking`)

- **Status:** Accepted
- **Date:** 2026-12-20
- **Module:** `01-concurrency-locking`

## Context

Concurrent balance debits, account-to-account transfers, limit updates, and background payout workers all contend on shared PostgreSQL rows. Choosing the wrong locking strategy—or misusing Hibernate/JPA annotations on PostgreSQL—causes silent lost updates, double spends, deadlocks, or thread-pool exhaustion.

## Decisions

### 1. Explicit `SET LOCAL lock_timeout` Instead of JPA `@QueryHint`
- **Problem:** Many JPA tutorials attach `@QueryHint(name = "jakarta.persistence.lock.timeout", value = "2000")` to `@Lock(LockModeType.PESSIMISTIC_WRITE)`. On PostgreSQL, `SELECT ... FOR UPDATE` syntax only supports `NOWAIT` (`0`) and `SKIP LOCKED` (`-2`); Hibernate **silently ignores** positive millisecond timeout hints, leaving transactions blocking indefinitely on a stuck lock holder.
- **Decision:** Execute `SET LOCAL lock_timeout = '<ms>ms'` inside the transaction (`PostgresLockTimeout`), scoped strictly to that transaction, and translate PostgreSQL SQLSTATE `55P03` (`lock_not_available`) into HTTP `503` / `LockAcquisitionTimeoutException`.

### 2. Deterministic Lock Ordering (`ORDER BY id ASC`) for Multi-Account Transfers
- **Problem:** When Transaction 1 transfers `A -> B` and Transaction 2 simultaneously transfers `B -> A`, locking `from` then `to` causes a classic circular-wait deadlock (`40P01`).
- **Decision:** Acquire both row locks in a single query sorted by primary key (`SELECT a FROM AccountEntity a WHERE a.id IN :ids ORDER BY a.id ASC` with `PESSIMISTIC_WRITE`). Both transactions lock the lower UUID first, eliminating circular wait completely.

### 3. Optimistic Locking Retries Strictly Outside `@Transactional`
- **Problem:** Catching `ObjectOptimisticLockingFailureException` inside an active `@Transactional` method reuses a stale Hibernate first-level cache and an aborted PostgreSQL transaction.
- **Decision:** `OptimisticAccountService` orchestrates retries outside any transaction using `TransactionTemplate` configured with `PROPAGATION_REQUIRES_NEW` plus capped exponential backoff with random jitter (`ThreadLocalRandom`).

### 4. HTTP `ETag` + `If-Match` for Stateless API Concurrency
- **Decision:** Map `@Version` directly to HTTP `ETag` on `GET /api/v1/accounts/{id}` and require `If-Match` on `PATCH /api/v1/accounts/{id}/daily-limit`. Missing headers return `428 Precondition Required`; stale versions or concurrent collisions return `412 Precondition Failed` without silent server-side overwrite.

### 5. `FOR UPDATE SKIP LOCKED` + Partial Index for Worker Queues
- **Decision:** `PayoutJobRepository.claimPendingBatch` uses native PostgreSQL `FOR UPDATE SKIP LOCKED` backed by a partial index `ON payout_jobs (created_at ASC, id ASC) WHERE status = 'PENDING'`. Concurrent workers never block each other and never claim duplicate jobs, while historical `COMPLETED` rows stay out of the hot index.

### 6. When to Choose Pessimistic vs. Optimistic Locking

| Workload Profile | Recommended Strategy | Why |
|---|---|---|
| Hot accounts (merchant settlement, treasury, omnibus pool) | **Pessimistic (`FOR UPDATE` + `lock_timeout`)** | High collision rate causes optimistic retry storms and wasted DB work |
| Retail customer wallets / profile settings | **Optimistic (`@Version` + retry or HTTP `ETag`)** | Low contention; zero row-lock holding time during reads |
| Multi-worker background job queues | **`FOR UPDATE SKIP LOCKED`** | Non-blocking parallel throughput with strict single-claim semantics |

## Verification

Verified in `ConcurrencyLockingIntegrationTest` and `AccountETagControllerIntegrationTest` against real PostgreSQL 16 (Testcontainers):
- Deterministic lost-update reproduction on naive baseline (`NaiveAccountService`).
- 50-thread concurrent debit & double-spend prevention (`PessimisticAccountService`).
- 25-thread fresh-transaction retry convergence (`OptimisticAccountService`).
- 40-thread bidirectional transfer deadlock immunity vs. deterministic `40P01` reproduction without ordering.
- Bounded `lock_timeout` fast-fail (<2s) against a held row lock.
- 10-worker / 100-job `SKIP LOCKED` exact-once claim guarantee.
- HTTP `200` / `412` / `428` ETag lifecycle.
