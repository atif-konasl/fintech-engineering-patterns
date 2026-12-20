# ADR-007: Transactional Outbox & Idempotent Consumer (`04-transactional-outbox`)

- **Status:** Accepted
- **Date:** 2026-12-20
- **Module:** `04-transactional-outbox`

## Context

Payment services routinely need to persist state to PostgreSQL **and** notify downstream services (ledger, notifications, fraud, reporting) over Kafka. Performing both writes directly in a service method creates the classic **dual-write problem**:
- If the DB commits and Kafka fails (or the pod crashes), downstream systems silently miss the payment forever.
- If Kafka publishes before DB commit and the DB rolls back, downstream systems act on a phantom payment.

Two-phase commit (XA/2PC) across PostgreSQL and Kafka is brittle, slow, and unsupported by modern Kafka deployments.

## Decisions

### 1. Atomic Single-Database Outbox Write (`OutboxPaymentService`)
- **Decision:** Persist `outbox_payments` and `outbox_events` in the **same PostgreSQL ACID transaction**. Either both commit or both roll back—zero phantom events and zero lost events.

### 2. Multi-Replica Polling Relay with `FOR UPDATE SKIP LOCKED` (`OutboxRelay`)
- **Decision:** Relay due rows (`status = 'PENDING' AND next_attempt_at <= :now`) using PostgreSQL `FOR UPDATE SKIP LOCKED` backed by the partial index `idx_outbox_events_pending_poll (next_attempt_at, created_at, id) WHERE status = 'PENDING'`.
- **Ordering:** Publish each record to Kafka using `aggregate_id` as the Kafka partition key (`acks=all`, `enable.idempotence=true`) so all events for a given payment land on the same partition in chronological order.
- **Poison-Pill Isolation:** Failed publishes increment `attempts` and push `next_attempt_at` forward with capped exponential backoff, transitioning to `DEAD_LETTER` after `maxAttempts` so one malformed/failing message never head-of-line blocks healthy events.

### 3. Effectively-Once Downstream Processing (`processed_events`)
- **Reality:** Outbox + Kafka guarantees **at-least-once** delivery (if a relay crashes after Kafka acks but before committing `status = 'PUBLISHED'`, the event will be published again).
- **Decision:** Downstream consumers (`PaymentNotificationProcessor`) run inside `@Transactional` and first execute:
  ```sql
  INSERT INTO processed_events (event_id, consumer_group, processed_at)
  VALUES (:eventId, :consumerGroup, :processedAt)
  ON CONFLICT (event_id, consumer_group) DO NOTHING
  ```
  The downstream side effect (`payment_notifications` insert) executes **only** if `1` row was inserted, inside the **same** database transaction. Combined with manual record-level Kafka offset acknowledgment (`ack-mode: record`, `enable-auto-commit: false`), duplicate deliveries become harmless no-ops.

### 4. Polling Relay vs. Log-Based CDC (Debezium) Trade-Off

| Dimension | Polling Relay (`SKIP LOCKED`) *(Implemented here)* | Log-Based CDC (Debezium + Postgres WAL) |
|---|---|---|
| Operational complexity | **Low** — zero extra infrastructure beyond existing Spring app + Postgres | **High** — requires Kafka Connect, Debezium connector, replication slot monitoring |
| Delivery latency | Sub-second (`poll-interval-ms: 500`) | Near real-time (~10–50ms from WAL tailing) |
| Database load | Low with partial index `WHERE status = 'PENDING'`; watch polling QPS at extreme scale | Minimal query load; watch WAL disk retention if connector stalls |
| Best fit | 90% of FinTech services up to thousands of events/sec | Ultra-high-throughput event backbones with dedicated streaming platform team |

## Verification

Verified in `OutboxEventStateTest` and `TransactionalOutboxIntegrationTest` (PostgreSQL 16 + Redpanda):
- End-to-end atomic capture → relay → Redpanda → consumer notification.
- Simulated broker outage preserves committed payment, applies exponential backoff, and delivers cleanly on recovery.
- Poison event moves to `DEAD_LETTER` after `maxAttempts` without blocking healthy events.
- 5x duplicate Kafka delivery of the same `event_id` creates strictly 1 downstream notification.
- 5 concurrent relay workers drain 20 pending events with zero contention via `SKIP LOCKED`.
