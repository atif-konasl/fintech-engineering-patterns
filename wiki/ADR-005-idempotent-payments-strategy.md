# ADR-005: Idempotent Payments & Atomic Claim Strategy (`02-idempotent-payments`)

- **Status:** Accepted
- **Date:** 2026-12-20
- **Module:** `02-idempotent-payments`

## Context

In payment APIs, network timeouts, mobile retries, load-balancer retries, and accidental double-clicks routinely deliver the same `POST /payments` request multiple times—sometimes sequentially, sometimes within the same millisecond. Without strict idempotency backed by durable storage, clients risk double-charging customers.

## Decisions

### 1. Composite Unique Scope `(merchant_id, idempotency_key)` + Defense-in-Depth
- **Decision:** Scope keys by `(merchant_id, idempotency_key)` rather than globally so one tenant cannot probe or collide with another tenant's keys.
- **Defense-in-Depth:** Place a matching `UNIQUE (merchant_id, idempotency_key)` constraint on **both** `idempotency_records` and `payments`. Even if application code had a bug, PostgreSQL guarantees a second payment row cannot be persisted.

### 2. Atomic Claim via `INSERT ... ON CONFLICT DO NOTHING` (Avoiding Poisoned Postgres Transactions)
- **Problem:** A common JPA mistake is calling `repository.save()` and catching `DataIntegrityViolationException` inside an active `@Transactional` method. On PostgreSQL, a constraint violation immediately aborts the transaction (`SQLSTATE 25P02: current transaction is aborted`) and poisons Hibernate's `Session`, breaking any subsequent read/replay attempt in that transaction.
- **Decision:** Execute a short `REQUIRES_NEW` claim transaction using native PostgreSQL `INSERT INTO idempotency_records (...) VALUES (...) ON CONFLICT (merchant_id, idempotency_key) DO NOTHING`:
  - `1` row inserted → caller owns the claim.
  - `0` rows inserted → caller loads the existing row with `SELECT ... FOR UPDATE` inside the same clean transaction to inspect its `request_hash`, `status`, and `locked_until`.

### 3. Canonical SHA-256 Request Fingerprinting
- **Decision:** Hash `HTTP_METHOD + "\n" + PATH + "\n" + canonicalJson(payload)` where JSON object keys are recursively sorted before serialization (`RequestFingerprintService`).
- **Why:** Reordering JSON fields or changing whitespace will **not** trigger false positives, while reusing an `Idempotency-Key` with a different amount, currency, or destination reliably returns `422 Unprocessable Entity` (`IDEMPOTENCY_KEY_PAYLOAD_MISMATCH`).

### 4. Exact-Match Atomic Completion & Stored `TEXT` Response Body
- **Decision:** Execute the payment insert and update `idempotency_records` to `COMPLETED` (with `response_status` and serialized `response_body`) inside a **single PostgreSQL transaction**.
- **Why `TEXT` instead of `JSONB` for `response_body`?** Storing the exact serialized JSON string guarantees byte-for-byte identical HTTP replay (preserving field order/formatting) without Hibernate 6 `jsonb` type-cast friction on native SQL.
- **HTTP Headers:** Emit `Idempotency-Replayed: false` on first execution and `Idempotency-Replayed: true` on replays.

### 5. Handling In-Flight Races, Crashed Workers, and Transient 5xx Failures
- **Active `IN_PROGRESS` (`locked_until > now`):** Return `409 Conflict` with `Retry-After: 1` header rather than silently blocking HTTP threads.
- **Expired `IN_PROGRESS` (`locked_until <= now`):** Treated as a crashed worker; safely reclaimed under `FOR UPDATE` by extending `locked_until` before executing.
- **Unexpected Runtime / 5xx Failures:** The business transaction rolls back and a cleanup `REQUIRES_NEW` transaction deletes the `IN_PROGRESS` claim so client retries with the same `Idempotency-Key` succeed rather than being permanently stuck.

### 6. Bounded Storage via TTL Cleanup
- **Decision:** Each record carries `expires_at` (default 24h, indexed via `idx_idempotency_expires_at`) purged periodically by `IdempotencyCleanupJob`.

## Alternatives Considered

- **Redis-only idempotency (`SET NX EX`):** Fast, but introduces a dual-write split between Redis and PostgreSQL (payment can commit in Postgres while Redis write fails or evicts under memory pressure, causing a double charge). Storing idempotency in the same PostgreSQL database gives true ACID atomicity with the `payments` table.
- **Serializing concurrent identical requests by blocking until completion:** Ties up Tomcat servlet threads and HikariCP connections under retry storms. Returning `409 Conflict` + `Retry-After` (matching Stripe's API contract) protects thread pools cleanly.

## Verification

Verified in `RequestFingerprintServiceTest` and `IdempotentPaymentsIntegrationTest`:
- Sequential retry returns byte-identical `201 Created` body with `Idempotency-Replayed: true`.
- Key reuse with modified amount returns `422 Unprocessable Entity` with zero duplicate payments.
- 20 concurrent identical requests create strictly 1 payment row.
- Deterministic in-flight race returns `409 Conflict` + `Retry-After: 1`.
- Cross-merchant isolation, expired `IN_PROGRESS` lock reclamation, transient error claim release, and TTL cleanup all pass.
