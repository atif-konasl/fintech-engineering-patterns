# ADR-001: Gradle Multi-Module Monorepo, Convention Plugins & Toolchain

- **Status:** Accepted
- **Date:** 2026-12-20
- **Scope:** Repository-wide build and test infrastructure

## Context

We want each FinTech pattern (`01-concurrency-locking` through `08-resilience-and-rate-limiting`) to be an **isolated, runnable Spring Boot application** with its own Flyway migrations and test suite, while sharing domain primitives (`Money`, error handling) and Testcontainers harnesses without duplicating build boilerplate across 9 modules.

## Decision

1. **Gradle 8.10.2 (Kotlin DSL) Multi-Module Monorepo** with a checked-in Gradle Wrapper (`./gradlew`).
2. **Centralized Version Catalog (`gradle/libs.versions.toml`)** shared by both the root project and `buildSrc`.
3. **`buildSrc` Convention Plugins instead of `subprojects {}`:**
   - `fintech.kotlin-library`: JVM 21 toolchain, `-Xjsr305=strict`, Spring Boot & Testcontainers BOMs, JUnit 5 test logging.
   - `fintech.spring-module`: composes `fintech.kotlin-library` with `kotlin("plugin.spring")`, `kotlin("plugin.jpa")`, `allOpen` for JPA annotations, and `org.springframework.boot`.
4. **Java Test Fixtures (`java-test-fixtures`) in `common`:**
   - Exposes reusable singleton Testcontainers base classes (`AbstractPostgresTest`, `AbstractRedisTest`, `AbstractKafkaTest`) and `ConcurrencyHarness` to every pattern module via `testImplementation(testFixtures(project(":common")))` without leaking test dependencies onto production classpaths.
5. **Stack Versions:**
   - **JDK 21** (LTS), **Kotlin 2.0.21**, **Spring Boot 3.4.2**, **PostgreSQL 16**, **Redis 7**, **Redpanda** (Kafka-wire-compatible single binary with ~3x faster Testcontainers startup than multi-container Zookeeper/Kafka).
6. **Spring Boot `@ServiceConnection` for Testcontainers:**
   - Replaces manual `@DynamicPropertySource` wiring where possible and shares a single container instance per JVM test run to keep `./gradlew check` fast.

## Alternatives Considered

- **Single Spring Boot app with packages per pattern:** Rejected because Flyway migrations, Spring beans, and `application.yml` settings would collide across patterns and obscure each pattern's minimal footprint.
- **Root `subprojects {}` block:** Rejected because cross-project configuration breaks Gradle configuration cache and makes library vs. bootable-app separation messy.
- **H2 in-memory DB for tests:** Strongly rejected. H2 cannot faithfully reproduce PostgreSQL row locking (`FOR UPDATE`, `SKIP LOCKED`, `lock_timeout`, deadlock code `40P01`), `ON CONFLICT`, or `DEFERRABLE` constraint triggers. Real PostgreSQL via Testcontainers is mandatory.

## Consequences

- Every module stays ~25 lines of clean `build.gradle.kts`.
- `./gradlew check` runs real PostgreSQL/Redis/Redpanda concurrency tests on any machine with Docker and in GitHub Actions CI with zero manual setup.
- Trade-off: Running integration tests requires a local Docker runtime (Docker Desktop, Colima, or OrbStack).
