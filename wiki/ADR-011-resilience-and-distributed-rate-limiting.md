# ADR-011: Distributed Rate Limiting & PSP Resilience (`08-resilience-and-rate-limiting`)

- **Status:** Accepted
- **Date:** 2026-12-20
- **Module:** `08-resilience-and-rate-limiting`

## Context

Payment gateways sit between two sources of instability:
1. **Inbound traffic spikes & abusive clients** that can overwhelm checkout APIs or brute-force card/OTP endpoints.
2. **Outbound PSP / card-scheme outages** where slow timeouts or 503 storms can exhaust Tomcat servlet threads and cascade into a full platform outage—or where blindly retrying `4xx` card declines triggers issuer fraud blocks.

## Decisions

### 1. Atomic Redis Lua Rate Limiting (Two Algorithms)
Executing `GET` → compute → `SET` from application code suffers race conditions under concurrency (allowing bursts well above the configured limit). Instead, both algorithms run atomically on Redis via server-side Lua scripts:
- **Token Bucket (`token_bucket.lua`):** Stores `{tokens, ts}` in a Redis hash, refills smoothly at `refillTokensPerSecond`, and permits controlled bursts up to `capacity`. Best for merchant payment APIs with legitimate bursty checkout traffic.
- **Sliding Window Log (`sliding_window.lua`):** Uses a Redis Sorted Set (`ZREMRANGEBYSCORE`, `ZCARD`, `ZADD`, `PEXPIRE`) for exact rolling-window enforcement without fixed-window boundary double-bursts. Best for strict compliance/anti-abuse limits (OTP, card-testing prevention).

### 2. Explicit Fail-Open vs. Fail-Closed Redis Degradation Policy
- **Decision:** `RateLimitFailureMode` makes Redis outage handling explicit per service/route:
  - `FAIL_OPEN` (default for payment checkout): admits requests if Redis is unreachable so a cache blip never causes a revenue-halting outage.
  - `FAIL_CLOSED` (for auth/PIN/OTP endpoints): returns `503 Service Unavailable` with `Retry-After` rather than exposing brute-force surface when rate limiting is blind.

### 3. Standard HTTP Rate-Limit Contract (`RateLimitingFilter`)
- Implemented as a `OncePerRequestFilter` emitting `X-RateLimit-Limit`, `X-RateLimit-Remaining`, `X-RateLimit-Algorithm`, and on rejection `429 Too Many Requests` + `Retry-After` + RFC 7807 `ProblemDetail`.

### 4. Resilience4j Aspect Ordering & Exception Hygiene (`ResilientPspClient`)
- **Exception Classification (Critical FinTech Safety Rule):**
  - `PspTransientException` (`502/503/504`, network timeout): **Retried** with exponential backoff + randomized jitter (safe because every charge carries an `Idempotency-Key`) and **recorded** as a Circuit Breaker failure.
  - `PspBusinessRejectionException` (`400/402/422` card declined, invalid IBAN): **Never retried** and **ignored** by the Circuit Breaker—otherwise normal customer declines would trip the breaker and take down healthy traffic!
- **Aspect Execution Order (`application.yml`):**
  - `circuit-breaker-aspect-order: 1`, `retry-aspect-order: 2` (`Retry` wraps `CircuitBreaker` which wraps `Bulkhead`). Each retry attempt is observed by the Circuit Breaker, and if the breaker trips `OPEN`, retries halt immediately instead of hammering an already-dead PSP.
- **Observability:** Actuator exposes `/actuator/health`, `/actuator/circuitbreakers`, `/actuator/retries`, and `/actuator/bulkheads`.

### 5. Zero-JPA Module Isolation
- Because `common` declares `spring-boot-starter-data-jpa` as `compileOnly` (ADR-001), `08-resilience-and-rate-limiting` runs cleanly on Web + Redis + Resilience4j without pulling in Hibernate or requiring a PostgreSQL `DataSource`.

## Verification

Verified in `RateLimiterLuaAndFailureModeTest`, `ResilientPspClientTest`, and `ResilienceAndRateLimitingIntegrationTest` (Redis 7 Testcontainers):
- Both Lua scripts load cleanly; `FAIL_OPEN` and `FAIL_CLOSED` degradation modes behave deterministically on simulated Redis loss.
- 30 concurrent threads hitting a 10-token bucket produce strictly 10 allowed and 20 rejected (`429`).
- Sliding window HTTP filter returns `429` + `Retry-After` on the 6th request and admits traffic again after the window slides.
- Resilience4j retries transient 503s, ignores 422 business declines with 0 retries and `CLOSED` circuit, and transitions `CLOSED → OPEN → HALF_OPEN → CLOSED` during sustained PSP outage and recovery.
