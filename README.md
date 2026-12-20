# FinTech Engineering Patterns (Kotlin + Spring Boot + Hibernate/JPA + Flyway)

A production-oriented reference monorepo demonstrating core distributed systems, concurrency, and financial data-integrity patterns using **Kotlin 2.0**, **Spring Boot 3.4**, **Hibernate/JPA**, **Flyway**, **PostgreSQL 16**, **Redis 7**, **Redpanda (Kafka)**, and **Testcontainers**.

Every implementation decision and trade-off is documented as an Architecture Decision Record (ADR) in [`wiki/`](wiki/Home.md).

## Modules

| # | Module | Pattern Focus | Status |
|---|---|---|---|
| 00 | [`common`](common) | Exact minor-unit `Money`, RFC 7807 error handling, proxy-safe JPA base, Testcontainers + `ConcurrencyHarness` fixtures | Implemented |
| 01 | [`01-concurrency-locking`](01-concurrency-locking) | Naive anti-pattern vs. Pessimistic (`FOR UPDATE` + `lock_timeout` + deadlock ordering), Optimistic (`@Version` + fresh-tx retry), HTTP `ETag`/`If-Match`, `FOR UPDATE SKIP LOCKED` job queue | Implemented |
| 02 | [`02-idempotent-payments`](02-idempotent-payments) | `Idempotency-Key`, canonical SHA-256 fingerprinting, atomic `ON CONFLICT` claim, replay & `409`/`422` handling | Implemented |
| 03 | [`03-double-entry-ledger`](03-double-entry-ledger) | Immutable `@Immutable` ledger, Postgres `DEFERRABLE` balance & immutability triggers, reversals, `asOf` balances | Implemented |
| 04 | [`04-transactional-outbox`](04-transactional-outbox) | Atomic payment + outbox write, `SKIP LOCKED` Kafka relay with backoff/DLQ, idempotent consumer | Implemented |
| 05 | [`05-distributed-locks-fencing`](05-distributed-locks-fencing) | Owner-verified Redis Lua locks + monotonic Postgres fencing tokens (`last_fencing_token < :token`) | Implemented |
| 06 | [`06-payment-saga-orchestration`](06-payment-saga-orchestration) | Durable Saga state machine, idempotent wallet holds, reverse compensations, `SKIP LOCKED` crash recovery | Implemented |
| 07 | [`07-reconciliation-engine`](07-reconciliation-engine) | Streaming O(1)-memory CSV/JSONL parser, SHA-256 idempotency, chunked staging & 5-category SQL break classifier | Implemented |
| 08 | [`08-resilience-and-rate-limiting`](08-resilience-and-rate-limiting) | Atomic Redis Lua Token Bucket & Sliding Window (`FAIL_OPEN`/`FAIL_CLOSED`) + Resilience4j CircuitBreaker/Retry/Bulkhead PSP client | Implemented |

## Prerequisites

- **JDK 21**
- **Docker** (Docker Desktop, Colima, or OrbStack) for Testcontainers integration tests and optional `docker compose up -d`.

## Quickstart

```bash
# Run all unit and Testcontainers integration tests
./gradlew check

# Run a single module's test suite
./gradlew :01-concurrency-locking:test

# Optional: start local Postgres, Redis, and Redpanda for manual exploration
docker compose up -d
```

## Architecture, Plan & Contributor Guide

- **Engineering Wiki & ADRs:** See [`wiki/Home.md`](wiki/Home.md) for `ADR-001` through `ADR-011`.
- **Implementation Plan:** See [`PLAN.md`](PLAN.md) for the phased architecture roadmap and verification matrix.
- **Agent & Contributor Guidelines:** See [`AGENT.md`](AGENT.md) for build commands, Kotlin/JPA/Postgres rules, and git workflow.
