# FinTech Engineering Patterns — Architecture & Implementation Wiki

This wiki captures the **why** behind every architectural, library, database, and Spring/Hibernate decision made across `fintech-engineering-patterns`.

Decisions are recorded as lightweight **Architecture Decision Records (ADRs)**: each documents the context, chosen approach, rejected alternatives, and concrete gotchas verified in code.

## Foundation ADRs

| ADR | Title | Scope | Status |
|---|---|---|---|
| [ADR-001](ADR-001-gradle-multi-module-and-toolchain.md) | Gradle Multi-Module Monorepo, Convention Plugins & Toolchain | Repository-wide | Accepted |
| [ADR-002](ADR-002-kotlin-jpa-hibernate-standards.md) | Kotlin + Hibernate/JPA & Flyway Production Standards | All JPA modules | Accepted |
| [ADR-003](ADR-003-money-and-time-modeling.md) | Money Representation, Currency Safety & Time Modeling | `common` & Domain | Accepted |

## Module Decision Logs

| ADR | Module | Key Engineering Decisions | Status |
|---|---|---|---|
| [ADR-004](ADR-004-concurrency-locking-strategy.md) | `01-concurrency-locking` | Postgres `SET LOCAL lock_timeout` vs Hibernate hints, deterministic lock ordering, fresh-transaction optimistic retries, ETag/If-Match, `FOR UPDATE SKIP LOCKED` | Accepted |
| [ADR-005](ADR-005-idempotent-payments-strategy.md) | `02-idempotent-payments` | Atomic `ON CONFLICT DO NOTHING` claim, canonical SHA-256 request fingerprinting, single-tx payment+replay commit, `409 Retry-After` vs stale-lock reclaim | Accepted |
| [ADR-006](ADR-006-double-entry-ledger-design.md) | `03-double-entry-ledger` | `@Immutable` entities, PostgreSQL `BEFORE UPDATE/DELETE` immutability triggers, `DEFERRABLE` balance constraint trigger, reversals, `asOf` balances | Accepted |
| [ADR-007](ADR-007-transactional-outbox-and-idempotent-consumer.md) | `04-transactional-outbox` | Atomic outbox write, `SKIP LOCKED` Kafka relay with backoff/DLQ, `processed_events` idempotent consumer, Polling vs. Debezium CDC trade-offs | Accepted |
| [ADR-008](ADR-008-distributed-locks-and-fencing-tokens.md) | `05-distributed-locks-fencing` | Atomic owner-checked Redis Lua locks (`acquire`/`extend`/`release`), Postgres `last_fencing_token < :token` guard, Kleppmann GC-pause defense | Accepted |
| [ADR-009](ADR-009-payment-saga-orchestration.md) | `06-payment-saga-orchestration` | Validated `SagaState` state machine, tx-isolated Fraud/PSP calls, idempotent `wallet_holds`, `REFUND_PSP -> RELEASE_HOLD` compensations, `SKIP LOCKED` recovery | Accepted |
| [ADR-010](ADR-010-streaming-reconciliation-engine.md) | `07-reconciliation-engine` | O(1)-heap streaming CSV/JSONL parser, SHA-256 file idempotency, chunked JDBC staging + set-based SQL classification of 5 break types | Accepted |
| [ADR-011](ADR-011-resilience-and-distributed-rate-limiting.md) | `08-resilience-and-rate-limiting` | Atomic Redis Lua Token Bucket & Sliding Window, `FAIL_OPEN`/`FAIL_CLOSED` degradation, Resilience4j CircuitBreaker/Retry/Bulkhead exception hygiene | Accepted |
