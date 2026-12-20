# ADR-008: Distributed Locks & Monotonic Fencing Tokens (`05-distributed-locks-fencing`)

- **Status:** Accepted
- **Date:** 2026-12-20
- **Module:** `05-distributed-locks-fencing`

## Context

In FinTech batch settlement and payout orchestration, teams often introduce a Redis distributed lock (`SET lockKey value NX PX ttl`) to ensure only one worker processes a settlement batch at a time. However, as Martin Kleppmann famously demonstrated, **a lease-based distributed lock alone cannot guarantee data safety**:

1. Worker A acquires a Redis lock with a 1-second TTL.
2. Worker A hits a JVM stop-the-world GC pause (or network stall) lasting 1.5 seconds.
3. Redis expires Worker A's lease; Worker B legitimately acquires the lock and commits settlement state to PostgreSQL.
4. Worker A resumes, unaware its lease expired, overwrites Worker B's committed state in PostgreSQL, and executes a naive `DEL lockKey`—destroying Worker B's active lock.

## Decisions

### 1. Atomic Owner-Checked Redis Lua Scripts (`RedisFencedLockService`)
- **Acquire (`acquire_fenced_lock.lua`):** Executes `SET lockKey ownerToken NX PX ttlMs` and, only if acquired, atomically executes `INCR fencingSeqKey` in the same single-threaded Lua execution, returning a strictly increasing fencing token (`> 0`).
- **Extend (`extend_fenced_lock.lua`):** Checks `GET lockKey == ownerToken` before calling `PEXPIRE` so only the true active leaseholder can renew its lease.
- **Release (`release_fenced_lock.lua`):** Checks `GET lockKey == ownerToken` before calling `DEL` so a stalled Worker A can **never** delete Worker B's lock.

### 2. Storage-Side Monotonic Fencing Guard in PostgreSQL (`SettlementBatchRepository`)
- **Decision:** Every protected row (`settlement_batches`) tracks `last_fencing_token BIGINT NOT NULL DEFAULT 0`.
- Every guarded update executes:
  ```sql
  UPDATE settlement_batches
  SET status = :status,
      settled_amount_minor = :settledAmountMinor,
      last_fencing_token = :fencingToken,
      updated_by = :workerId,
      updated_at = :updatedAt
  WHERE id = :id
    AND last_fencing_token < :fencingToken
  ```
- If `0` rows are affected, `FencedSettlementService` throws `StaleFencingTokenException` (`409 Conflict`). Safety is now enforced **by the storage engine itself**, independent of wall-clock skew, GC pauses, or network delays.
- Additionally, `settlement_audit_log` has `UNIQUE (batch_id, fencing_token)` for an immutable audit trail of accepted tokens.

### 3. Lock Acquisition Outside the Database Transaction
- **Decision:** `FencedSettlementService.settleBatchUnderLock` acquires and releases the Redis lock strictly **outside** `@Transactional` (`applyFencedSettlement`), preventing HikariCP database connections from being held while waiting on Redis or doing pre-commit work.

### 4. Production Durability Caveat: Redis `INCR` vs. Consensus/Postgres Sequences
- **Important Trade-Off:** Redis replication is asynchronous by default. If a primary Redis node crashes before replicating its `INCR` counter to a replica (or restarts without `appendfsync always`), a Redis-backed fencing counter could regress below PostgreSQL's `last_fencing_token`.
- **Mitigation Options in Production:**
  - When PostgreSQL is already the protected store, you can issue fencing tokens from a **PostgreSQL `SEQUENCE`** (`nextval('fencing_token_seq')`)—guaranteed crash-safe and monotonic across restarts—while still using Redis for fast lock coordination.
  - For multi-store coordination (e.g., object storage + DB + external PSP), use a Raft/Zab consensus store (**etcd**, **ZooKeeper**, or **Consul**) whose revision/zxid provides linearizable monotonic fencing tokens.

## Verification

Verified in `FencedLockContractTest` and `DistributedLockFencingIntegrationTest` (PostgreSQL 16 + Redis 7):
- Full Kleppmann GC-pause scenario: Worker A stalls past TTL, Worker B writes with token 2, Worker A wakes up and is rejected by PostgreSQL (`StaleFencingTokenException`), and Worker A's unlock cannot delete Worker B's Redis lock.
- Forged/stale owner cannot extend or release an active lock.
- 20 concurrent threads racing on the same resource key achieve strict mutual exclusion (1 winner, 19 `null`).
- Sequential acquisitions produce strictly increasing tokens (`1, 2, 3`).
