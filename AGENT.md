# AGENT.md — Engineering & Coding Agent Guide

Instructions for AI coding agents and contributors working in `fintech-engineering-patterns`.

## 1. Repository Layout

- `gradle/libs.versions.toml` — Single source of truth for all plugin and library versions.
- `buildSrc/` — Gradle convention plugins:
  - `fintech.kotlin-library` — Kotlin 2.0.21, JDK 21 toolchain, Spring Boot & Testcontainers BOMs, JUnit 5.
  - `fintech.spring-module` — Adds Spring Boot 3.4.2, `plugin.spring`, `plugin.jpa`, and `allOpen` for JPA annotations.
- `common/` — Shared primitives (`Money`, `BaseEntity`, `ClockConfig`, `DomainException`, `GlobalExceptionHandler`) and `testFixtures` (`PostgresTestContainerConfig`, `RedisTestContainerConfig`, `RedpandaTestContainerConfig`, `ConcurrencyHarness`).
- `01-*` through `08-*` — Isolated, independently runnable Spring Boot applications demonstrating one FinTech pattern each.
- `wiki/` — Architecture Decision Records (`ADR-001`..`ADR-011`) indexed in `wiki/Home.md`.
- `PLAN.md` — Phased roadmap and module status.

## 2. Build & Test Commands

```bash
# Compile all main, testFixtures, and test sources across all modules
./gradlew testClasses

# Package all 8 executable Spring Boot JARs
./gradlew bootJar

# Full verification (unit + Testcontainers integration tests; requires Docker)
./gradlew check

# Single module test suite (requires Docker for Testcontainers tests)
./gradlew :01-concurrency-locking:test

# Fast unit tests without Docker
./gradlew :common:test \
  :01-concurrency-locking:test --tests '*AccountEntityTest' \
  :02-idempotent-payments:test --tests '*RequestFingerprintServiceTest' \
  :03-double-entry-ledger:test --tests '*LedgerAccountingTest' \
  :04-transactional-outbox:test --tests '*OutboxEventStateTest' \
  :05-distributed-locks-fencing:test --tests '*FencedLockContractTest' \
  :06-payment-saga-orchestration:test --tests '*SagaStateMachineTest' \
  :07-reconciliation-engine:test --tests '*SettlementFileParserAndClassifierTest' \
  :08-resilience-and-rate-limiting:test --tests '*RateLimiterLuaAndFailureModeTest' --tests '*ResilientPspClientTest'
```

## 3. Non-Negotiable Engineering Rules

### Kotlin + Hibernate/JPA
- **Never** use Kotlin `data class` for `@Entity` classes. Extend `BaseEntity` (regular `class`, client-generated `UUID`, Hibernate proxy-safe `equals`/`hashCode`).
- Keep `spring.jpa.open-in-view=false` and `spring.jpa.hibernate.ddl-auto=validate` in every JPA module.
- All `@ManyToOne` and `@OneToOne` associations must explicitly use `fetch = FetchType.LAZY`.
- Keep `spring-boot-starter-data-jpa` and `spring-boot-starter-web` as `compileOnly` in `common/build.gradle.kts` so non-JPA modules (like `08-resilience-and-rate-limiting`) do not inherit unwanted `DataSource` auto-configuration.
- Avoid `/**` inside Kotlin KDoc comments (Kotlin parses nested block comments, so `/api/v1/**` breaks compilation).

### PostgreSQL + Flyway
- Schema changes must go in immutable Flyway migrations (`src/main/resources/db/migration/V*__*.sql`). Never rely on Hibernate DDL generation.
- Use `VARCHAR(3) NOT NULL CHECK (char_length(currency) = 3)` instead of `CHAR(3)` to prevent PostgreSQL `bpchar` trailing-space quirks and Hibernate 6 `ddl-auto=validate` mismatches.
- Use `TIMESTAMPTZ` mapped to `java.time.Instant` everywhere; inject `java.time.Clock` rather than calling `Instant.now()` directly.
- For bounded pessimistic lock waits on PostgreSQL, execute `SET LOCAL lock_timeout = '<ms>ms'` inside the transaction—do not rely on JPA `@QueryHint("jakarta.persistence.lock.timeout", ...)` which PostgreSQL ignores for positive timeouts.
- Use `INSERT ... ON CONFLICT DO NOTHING` (or isolated `PROPAGATION_REQUIRES_NEW` transactions) rather than catching `DataIntegrityViolationException` inside an active `@Transactional` method (which poisons the PostgreSQL transaction with `SQLSTATE 25P02`).

### Financial Domain & Resilience
- **Never** use `Double` or `Float` for monetary amounts. Use `io.fintech.patterns.common.money.Money` (minor-unit `Long` + ISO-4217 `Currency`) or `BigDecimal` mapped to `NUMERIC(19, 4)`.
- **Never** perform external HTTP, Redis lock, or PSP network calls inside an open `@Transactional` database transaction.
- **Never** retry deterministic `4xx` business rejections (e.g., card declined, insufficient funds, payload mismatch) and never count them as Circuit Breaker failures.

### Testing
- Never introduce H2 or SQLite to mock PostgreSQL; use real PostgreSQL 16 / Redis 7 / Redpanda via `common`'s `testFixtures` (`@Import(PostgresTestContainerConfig::class)`, etc.).
- Use `ConcurrencyHarness` (`CyclicBarrier`) for deterministic multi-threaded race verification rather than brittle `Thread.sleep` timing guesses.
- Keep at least one fast pure-Kotlin unit test class per module so core logic stays testable even when Docker is stopped.

## 4. Documentation & Git Workflow

- **Document every significant engineering decision in `wiki/`:**
  - Add a new `wiki/ADR-NNN-<topic>.md` when introducing a module or changing an architectural standard.
  - Update `wiki/Home.md`, the affected module's `README.md`, and root `README.md` / `PLAN.md`.
- **Commit after every verified implementation:**
  - Verify compilation and tests before committing.
  - Use atomic Conventional Commits scoped to the module (e.g., `feat(03-double-entry-ledger): ...`, `docs: ...`).
  - Do not push to `origin` unless explicitly requested.
