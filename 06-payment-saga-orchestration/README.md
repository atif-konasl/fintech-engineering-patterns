# 06 — Payment Saga Orchestration

Demonstrates a durable PostgreSQL-backed Payment Saga Orchestrator coordinating local wallet holds, external fraud screening, and external PSP capture/refund with validated state transitions, idempotent compensations, and crash recovery.

See [ADR-009](../wiki/ADR-009-payment-saga-orchestration.md) for the full design rationale.

## Patterns Covered

1. **Explicit Validated State Machine (`SagaState`):** Guards every forward and compensating transition; blocks terminal mutations.
2. **Transaction-Isolated External Calls (`PaymentSagaOrchestrator`):** Short `REQUIRES_NEW` DB transactions for state persistence; external Fraud & PSP calls execute strictly outside DB transactions.
3. **Idempotent Wallet Holds (`WalletHoldService`):** Unique `wallet_holds(payment_id)` makes `reserveHold`, `captureHold`, and `releaseHold` safe under retries and crash recovery.
4. **Reverse-Order Compensation Chains:** Automatically unwinds `PSP_CAPTURED` via `COMPENSATING_REFUND_PSP -> COMPENSATING_RELEASE_HOLD -> FAILED`.
5. **Multi-Replica Crash Recovery (`SagaRecoveryWorker`):** Polls stuck non-terminal sagas via `FOR UPDATE SKIP LOCKED` backed by a partial index.

## Running Tests

```bash
# Full module suite (unit + real PostgreSQL 16 Testcontainers tests)
./gradlew :06-payment-saga-orchestration:test

# Unit tests only (no Docker required)
./gradlew :06-payment-saga-orchestration:test --tests '*SagaStateMachineTest'
```
