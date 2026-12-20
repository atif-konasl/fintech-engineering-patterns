# Implementation Plan: `fintech-engineering-patterns`

A production-grade **Kotlin + Spring Boot 3 + Hibernate/JPA + Flyway** multi-module monorepo demonstrating the eight core distributed systems, concurrency, and financial data-integrity patterns behind modern payment and banking backends.

Every architectural decision and trade-off is recorded in [`wiki/`](wiki/Home.md) (`ADR-001` through `ADR-011`).

---

## 1. Tech Stack & Toolchain

| Layer | Version / Choice | Rationale |
|---|---|---|
| Language & JVM | **Kotlin 2.0.21** on **JDK 21** (LTS) | K2 compiler, null-safety, virtual-thread ready |
| Build System | **Gradle 8.10.2** (Kotlin DSL + `gradle/libs.versions.toml` + `buildSrc`) | Centralized versions + convention plugins without `subprojects {}` anti-patterns |
| Framework | **Spring Boot 3.4.2** (Web, Data JPA, Validation, Actuator, AOP) | `@ServiceConnection` Testcontainers + RFC 7807 `ProblemDetail` |
| Persistence | **Hibernate 6.6.x** + **PostgreSQL 16** | Real row locking (`FOR UPDATE`, `SKIP LOCKED`, `lock_timeout`), deferrable triggers |
| Migrations | **Flyway** (`flyway-core` + `flyway-database-postgresql`) | Immutable versioned SQL migrations with `ddl-auto=validate` |
| Messaging & Cache | **Redis 7** (Spring Data Redis + Lua) & **Redpanda** (Kafka API) | Atomic server-side Lua scripts + lightweight Kafka-compatible broker |
| Resilience | **Resilience4j 2.2.0** (`resilience4j-spring-boot3`) | Circuit breaker, exponential-random-backoff retry, bulkhead |
| Testing | **JUnit 5**, **Testcontainers 1.20.4**, **AssertJ**, **Awaitility** | Zero-mock DB/Redis/Kafka concurrency verification via `./gradlew check` |

---

## 2. Repository & Module Architecture

```text
fintech-engineering-patterns/
├── AGENT.md                                   # Contributor & AI agent engineering guidelines
├── PLAN.md                                    # This phased implementation roadmap
├── README.md                                  # Quickstart & module index
├── buildSrc/                                  # Shared Gradle convention plugins
│   └── src/main/kotlin/
│       ├── fintech.kotlin-library.gradle.kts
│       └── fintech.spring-module.gradle.kts
├── gradle/
│   ├── libs.versions.toml                     # Centralized version catalog
│   └── wrapper/                               # Checked-in Gradle 8.10.2 wrapper
├── .github/workflows/ci.yml                   # Runs `./gradlew check`
├── docker-compose.yml                         # Local Postgres 16, Redis 7, Redpanda
├── wiki/                                      # Architecture Decision Records (ADR-001..ADR-011)
│
├── common/                                    # Money, BaseEntity, Clock, ProblemDetail + testFixtures
├── 01-concurrency-locking/                    # Naive vs. Pessimistic, Optimistic, ETag, SKIP LOCKED
├── 02-idempotent-payments/                    # Idempotency-Key, SHA-256 fingerprint, atomic claim
├── 03-double-entry-ledger/                    # @Immutable ledger, Postgres DEFERRABLE triggers, reversals
├── 04-transactional-outbox/                   # Outbox table, SKIP LOCKED Kafka relay, idempotent consumer
├── 05-distributed-locks-fencing/              # Redis Lua locks + monotonic Postgres fencing tokens
├── 06-payment-saga-orchestration/             # Durable Saga state machine, compensations, recovery
├── 07-reconciliation-engine/                  # Streaming CSV/JSONL parser, staging & SQL break matcher
└── 08-resilience-and-rate-limiting/           # Redis Lua rate limiters + Resilience4j PSP client
```

---

## 3. Cross-Cutting Engineering Standards

1. **Kotlin + Hibernate Safety (`ADR-002`):** `kotlin.plugin.jpa` + `kotlin.plugin.spring` + explicit `allOpen` on `@Entity`, `@MappedSuperclass`, `@Embeddable`; never use `data class` for `@Entity`; extend proxy-safe `BaseEntity`.
2. **OSIV Disabled & Strict Schema Validation (`ADR-002`):** `spring.jpa.open-in-view=false`, `spring.jpa.hibernate.ddl-auto=validate`, Flyway migrations with DB-level `CHECK`/`UNIQUE`/trigger invariants, `VARCHAR(3) CHECK (char_length(currency) = 3)` over `CHAR(3)`.
3. **Exact Money & Time Modeling (`ADR-003`):** Integer minor-unit `Money(Long, Currency)` (never `Double`/`Float`), UTC `TIMESTAMPTZ`, injectable `Clock`, RFC 7807 `ProblemDetail`.
4. **Transaction Hygiene:** Never execute external HTTP/Redis/PSP calls inside `@Transactional`; never catch `ObjectOptimisticLockingFailureException` or `DataIntegrityViolationException` and reuse the same Hibernate session/Postgres transaction.
5. **Deterministic Concurrency Verification:** Shared `ConcurrencyHarness` (`CyclicBarrier` + `ExecutorService`) and singleton `@ServiceConnection` Testcontainers in `common`'s `testFixtures`.

---

## 4. Phased Implementation Roadmap & Status

| Phase | Deliverable | Key Patterns & Guarantees | Wiki ADR | Status |
|---|---|---|---|---|
| **0** | Foundation & [`common`](common) | Gradle `buildSrc`, version catalog, `Money`, `BaseEntity`, `GlobalExceptionHandler`, Testcontainers `testFixtures`, `ConcurrencyHarness`, CI | [ADR-001](wiki/ADR-001-gradle-multi-module-and-toolchain.md), [ADR-002](wiki/ADR-002-kotlin-jpa-hibernate-standards.md), [ADR-003](wiki/ADR-003-money-and-time-modeling.md) | Done |
| **1** | [`01-concurrency-locking`](01-concurrency-locking) | Naive lost-update baseline, `FOR UPDATE` + `SET LOCAL lock_timeout`, `ORDER BY id ASC` deadlock elimination, fresh-tx `@Version` retry, HTTP `ETag`/`If-Match`, `FOR UPDATE SKIP LOCKED` worker queue | [ADR-004](wiki/ADR-004-concurrency-locking-strategy.md) | Done |
| **2** | [`02-idempotent-payments`](02-idempotent-payments) | Composite `(merchant_id, idempotency_key)` unique constraints, `INSERT ... ON CONFLICT DO NOTHING` claim, canonical SHA-256 payload fingerprint (`422`), `409 Retry-After`, expired lease reclaim, TTL cleanup | [ADR-005](wiki/ADR-005-idempotent-payments-strategy.md) | Done |
| **3** | [`03-double-entry-ledger`](03-double-entry-ledger) | `@Immutable` entities, PostgreSQL `BEFORE UPDATE/DELETE` immutability triggers, `DEFERRABLE INITIALLY DEFERRED` balance trigger, reversals (`reverses_entry_id UNIQUE`), normal-balance & `asOf` queries | [ADR-006](wiki/ADR-006-double-entry-ledger-design.md) | Done |
| **4** | [`04-transactional-outbox`](04-transactional-outbox) | Single-tx payment + outbox write, `SKIP LOCKED` Kafka relay keyed by `aggregate_id` with backoff/DLQ, `processed_events` (`ON CONFLICT DO NOTHING`) idempotent consumer | [ADR-007](wiki/ADR-007-transactional-outbox-and-idempotent-consumer.md) | Done |
| **5** | [`05-distributed-locks-fencing`](05-distributed-locks-fencing) | Owner-verified Redis Lua locks (`acquire`/`extend`/`release`) + Postgres `last_fencing_token < :token` storage guard proving Kleppmann GC-pause safety | [ADR-008](wiki/ADR-008-distributed-locks-and-fencing-tokens.md) | Done |
| **6** | [`06-payment-saga-orchestration`](06-payment-saga-orchestration) | Validated `SagaState` state machine, external Fraud/PSP calls outside DB tx, idempotent `wallet_holds`, reverse compensations (`REFUND_PSP -> RELEASE_HOLD`), `SKIP LOCKED` crash recovery | [ADR-009](wiki/ADR-009-payment-saga-orchestration.md) | Done |
| **7** | [`07-reconciliation-engine`](07-reconciliation-engine) | O(1)-heap streaming CSV/JSONL parser, SHA-256 file idempotency, 1,000-row JDBC batch staging, set-based SQL classification of 5 break categories, staging purge & break resolution | [ADR-010](wiki/ADR-010-streaming-reconciliation-engine.md) | Done |
| **8** | [`08-resilience-and-rate-limiting`](08-resilience-and-rate-limiting) | Atomic Redis Lua Token Bucket & Sliding Window (`FAIL_OPEN`/`FAIL_CLOSED`), HTTP `429`/`Retry-After` filter, Resilience4j `@CircuitBreaker`/`@Retry`/`@Bulkhead` with strict transient vs. `422` exception hygiene | [ADR-011](wiki/ADR-011-resilience-and-distributed-rate-limiting.md) | Done |

---

## 5. Verification Checklist

- **Compilation & Packaging:** `./gradlew testClasses bootJar` compiles all 9 modules and packages all 8 Spring Boot applications.
- **Unit Tests (no Docker):** Every module includes fast pure-Kotlin unit tests verifying domain invariants, Lua script loading, parsers, state machines, and Resilience4j behavior.
- **Full Integration & Concurrency Verification (requires Docker):** `./gradlew check` spins up real PostgreSQL 16, Redis 7, and Redpanda Testcontainers via `@ServiceConnection` and validates Flyway migrations (`ddl-auto=validate`), triggers, Lua scripts, Kafka delivery, and multi-threaded concurrency invariants.
