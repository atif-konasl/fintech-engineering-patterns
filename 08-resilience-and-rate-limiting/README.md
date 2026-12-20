# 08 — Resilience & Distributed Rate Limiting

Demonstrates edge protection via atomic Redis Lua rate limiters (Token Bucket & Sliding Window Log) and downstream PSP fault isolation via Resilience4j (`@CircuitBreaker`, `@Retry` with exponential random backoff, and `@Bulkhead`).

See [ADR-011](../wiki/ADR-011-resilience-and-distributed-rate-limiting.md) for the full design rationale, aspect ordering, and fail-open vs. fail-closed trade-offs.

## Patterns Covered

1. **Atomic Redis Lua Rate Limiters (`RedisRateLimiterService`):**
   - `token_bucket.lua`: Burst-tolerant smooth refill.
   - `sliding_window.lua`: Exact rolling-window enforcement via Redis `ZSET`.
   - Configurable `FAIL_OPEN` vs. `FAIL_CLOSED` behavior if Redis becomes unavailable.
2. **HTTP Rate-Limiting Filter (`RateLimitingFilter`):**
   - Emits `X-RateLimit-Limit`, `X-RateLimit-Remaining`, `X-RateLimit-Algorithm`, and `429 Too Many Requests` + `Retry-After` (RFC 7807 `ProblemDetail`).
3. **Resilience4j PSP Client (`ResilientPspClient`):**
   - Retries **only** transient errors (`PspTransientException`) with exponential random backoff.
   - Never retries and never counts deterministic business declines (`PspBusinessRejectionException` / `422`) against the Circuit Breaker.
   - Fails fast with `503 PSP_CIRCUIT_OPEN` when the circuit trips `OPEN`, automatically probing recovery via `HALF_OPEN`.

## Running Tests

```bash
# Full module suite (unit + real Redis 7 Testcontainers tests)
./gradlew :08-resilience-and-rate-limiting:test

# Unit tests only (no Docker required)
./gradlew :08-resilience-and-rate-limiting:test --tests '*RateLimiterLuaAndFailureModeTest' --tests '*ResilientPspClientTest'
```
