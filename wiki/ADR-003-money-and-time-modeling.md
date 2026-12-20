# ADR-003: Money Representation, Currency Safety & Time Modeling

- **Status:** Accepted
- **Date:** 2026-12-20
- **Scope:** `common` module and all domain services

## Context

Floating-point types (`Double`, `Float`) cannot represent base-10 decimals like `0.10` accurately (`0.1 + 0.2 == 0.30000000000000004`), causing silent penny-drift in financial ledgers. Similarly, implicit `Instant.now()` calls make TTL, expiration, and cutoff-window tests flaky.

## Decision

1. **Exact Integer Minor Units (`Money` value type in `common`):**
   - `Money(val minorUnits: Long, val currency: Currency)` stores amounts in the currency's smallest indivisible unit (e.g., `1050L` + `USD` = `$10.50`, `500L` + `JPY` = `¥500`).
   - Database columns store `BIGINT` (`*_minor`) alongside `CHAR(3)` ISO-4217 currency codes with explicit `CHECK` constraints (`balance_minor >= 0`, `amount_minor > 0`).
   - Arithmetic operations (`+`, `-`, `compareTo`) throw `CurrencyMismatchException` if currencies differ and use `Math.addExact` / `Math.subtractExact` to guard against silent `Long` overflow.
   - Where sub-minor precision is required (e.g., FX rates or micro-fees), modules will explicitly use `BigDecimal` mapped to PostgreSQL `NUMERIC(19, 4)` with explicit `RoundingMode.HALF_EVEN` (banker's rounding)—never `Double`/`Float`.
2. **UTC Timestamps (`TIMESTAMPTZ`) and Injectable `Clock`:**
   - All PostgreSQL timestamps use `TIMESTAMPTZ` (stored as UTC instants) mapped to `java.time.Instant` in Kotlin.
   - `common` exposes a default UTC `Clock` bean (`Clock.systemUTC()`) that services inject instead of calling `Instant.now()` directly, allowing tests to deterministically advance time for TTL expiry, lock timeouts, and saga recovery.
3. **Standardized API Errors (RFC 7807 `ProblemDetail`):**
   - `common` defines a sealed hierarchy of domain exceptions (`DomainException`, `InsufficientFundsException`, `ResourceNotFoundException`, `ConflictException`, `PreconditionFailedException`, `UnprocessableEntityException`) translated by `GlobalExceptionHandler` into RFC 7807 `application/problem+json` responses.

## Alternatives Considered

- **`BigDecimal` everywhere:** Viable, but `Long` minor units give faster arithmetic, compact 8-byte Postgres `BIGINT` storage, zero scale-normalization surprises (`BigDecimal("10.0") != BigDecimal("10.00")` in `.equals()`), and directly match Stripe/Adyen/Wise API conventions.
- **Joda-Money / JavaMoney (`javax.money`):** Adds external dependency weight for a small set of primitives; a focused ~90-line Kotlin `Money` class is clearer for educational and production transparency.

## Consequences

- Impossible to accidentally add `EUR` and `USD` or suffer floating-point rounding drift.
- API payloads explicitly communicate minor units (`amountMinor`) and ISO-4217 `currency`.
