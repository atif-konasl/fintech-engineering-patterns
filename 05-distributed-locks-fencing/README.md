# 05 — Distributed Locks & Fencing Tokens

Demonstrates why lease-based Redis locks alone cannot prevent data corruption under JVM GC pauses or network stalls—and how atomic owner-checked Lua scripts paired with PostgreSQL monotonic fencing tokens enforce true storage-side safety.

See [ADR-008](../wiki/ADR-008-distributed-locks-and-fencing-tokens.md) for the full design rationale and Redis vs. Postgres sequence / Raft consensus trade-offs.

## Patterns Covered

1. **Atomic Redis Lua Locks (`RedisFencedLockService`):**
   - `acquire_fenced_lock.lua`: Atomic `SET NX PX` + `INCR` monotonic fencing token.
   - `extend_fenced_lock.lua`: Owner-verified `GET == owner` lease extension.
   - `release_fenced_lock.lua`: Owner-verified `GET == owner` unlock preventing accidental deletion of another worker's lock.
2. **PostgreSQL Monotonic Fencing Guard (`SettlementBatchRepository`):**
   - `UPDATE ... WHERE id = :id AND last_fencing_token < :fencingToken` rejects stale lock holders with `StaleFencingTokenException` (`409 Conflict`).
3. **GC-Pause Simulation (`DistributedLockFencingIntegrationTest`):**
   - Deterministically reproduces Kleppmann's split-brain pause scenario against real Redis 7 + PostgreSQL 16 Testcontainers.

## Running Tests

```bash
# Full module suite (unit + real PostgreSQL 16 & Redis 7 Testcontainers tests)
./gradlew :05-distributed-locks-fencing:test

# Unit tests only (no Docker required)
./gradlew :05-distributed-locks-fencing:test --tests '*FencedLockContractTest'
```
