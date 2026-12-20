# 04 — Transactional Outbox & Idempotent Consumer

Eliminates the PostgreSQL-vs-Kafka dual-write problem by combining an atomic outbox table, a `FOR UPDATE SKIP LOCKED` Kafka relay with exponential backoff and dead-lettering, and an idempotent PostgreSQL consumer.

See [ADR-007](../wiki/ADR-007-transactional-outbox-and-idempotent-consumer.md) for architecture details and Polling vs. Debezium CDC trade-offs.

## Patterns Covered

1. **Atomic Business + Outbox Write (`OutboxPaymentService`):** Persists `outbox_payments` and `outbox_events` in one `@Transactional` boundary.
2. **Non-Blocking Multi-Replica Relay (`OutboxRelay`):** Claims due `PENDING` rows with `FOR UPDATE SKIP LOCKED` backed by a partial index, publishes via `KafkaTemplate` keyed by `aggregate_id` (`acks=all`, idempotent producer), and dead-letters poison events after `maxAttempts`.
3. **Effectively-Once Consumer (`PaymentNotificationProcessor` + `PaymentEventConsumer`):** Atomically deduplicates `(event_id, consumer_group)` in `processed_events` (`ON CONFLICT DO NOTHING`) inside the same transaction as the downstream side effect.

## Running Tests

```bash
# Full module suite (unit + real PostgreSQL 16 & Redpanda Testcontainers tests)
./gradlew :04-transactional-outbox:test

# Unit tests only (no Docker required)
./gradlew :04-transactional-outbox:test --tests '*OutboxEventStateTest'
```
