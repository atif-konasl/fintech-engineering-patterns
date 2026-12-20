# ADR-002: Kotlin + Hibernate/JPA & Flyway Production Standards

- **Status:** Accepted
- **Date:** 2026-12-20
- **Scope:** All modules using Spring Data JPA, Hibernate 6, and PostgreSQL

## Context

Kotlin and Hibernate have well-known friction points (final classes by default, `data class` semantics, lazy proxy initialization, persistence-context staleness on exceptions) that routinely cause subtle bugs in production financial systems.

## Decision

Every JPA module in this repository enforces the following rules:

1. **Compiler Plugins (`kotlin.plugin.jpa` + `kotlin.plugin.spring` + `allOpen`):**
   - `plugin.jpa` generates synthetic no-arg constructors for `@Entity`, `@MappedSuperclass`, and `@Embeddable`.
   - `plugin.jpa` does **not** open classes, so we explicitly configure `allOpen` for `@Entity`, `@MappedSuperclass`, and `@Embeddable` in `fintech.spring-module` so Hibernate can generate lazy bytecode proxies.
2. **Never use Kotlin `data class` for `@Entity`:**
   - `data class` generates `equals`/`hashCode`/`toString` over all constructor properties, which triggers unintended lazy loads (`LazyInitializationException` / N+1 queries) and breaks `Set`/`Map` lookups when mutable fields change.
   - Instead, entities extend `BaseEntity` (regular `open class`) with client-generated `UUID` primary keys and Hibernate-proxy-safe `equals`/`hashCode` (`Hibernate.getClass(this) == Hibernate.getClass(other)`).
3. **Disable Open-Session-in-View (`spring.jpa.open-in-view=false`):**
   - Keeps database connections strictly scoped to service transactions, preventing HTTP serialization or external network calls from exhausting HikariCP connection pools.
4. **Schema Governance (`spring.jpa.hibernate.ddl-auto=validate` + Flyway):**
   - Hibernate **never** generates or alters tables (`update`/`create` are forbidden).
   - Every schema change lives in immutable Flyway migrations (`db/migration/V*__*.sql`) with explicit PostgreSQL invariants (`CHECK`, `UNIQUE`, partial indexes, `TIMESTAMPTZ`, triggers).
   - `ddl-auto=validate` runs on every startup and test suite, failing fast if entity mappings drift from Flyway SQL.
   - Prefer `VARCHAR(3) CHECK (char_length(currency) = 3)` over `CHAR(3)` (`bpchar`): avoids both PostgreSQL trailing-space padding semantics and Hibernate 6 `ddl-auto=validate` `bpchar` vs `varchar` type-mismatch errors.
5. **Lazy-by-Default Associations:**
   - All `@ManyToOne` and `@OneToOne` mappings explicitly specify `fetch = FetchType.LAZY`.
6. **Transaction & Persistence-Context Hygiene:**
   - Never catch `ObjectOptimisticLockingFailureException` or `DataIntegrityViolationException` and continue executing inside the same `@Transactional` method—the Hibernate `Session` and PostgreSQL transaction are poisoned (`25P02: current transaction is aborted`). Retries and conflict recovery must occur across fresh transaction boundaries.
   - Never perform outbound HTTP calls (PSP, fraud APIs) inside an open `@Transactional` block.

## Alternatives Considered

- **Auto-generated DB identity keys (`GenerationType.IDENTITY`):** Rejected for entities where client-generated `UUID`s allow deterministic `equals`/`hashCode` before flush, enable Hibernate JDBC batching (`IDENTITY` disables batch inserts), and simplify idempotency/outbox correlation.
- **jOOQ / plain JDBC instead of JPA:** Valid in high-throughput ledger cores, but the repository specifically targets Spring Boot + Hibernate/JPA mastery (supplemented with native PostgreSQL SQL where JPA abstractions leak, such as `FOR UPDATE SKIP LOCKED` and `ON CONFLICT DO NOTHING`).

## Consequences

- Entities are slightly more verbose than `data class` DTOs, but immune to proxy/equality bugs.
- Every test run validates JPA mappings against real PostgreSQL Flyway schemas.
