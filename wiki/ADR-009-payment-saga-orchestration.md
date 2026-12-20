# ADR-009: Persistent Payment Saga Orchestration (`06-payment-saga-orchestration`)

- **Status:** Accepted
- **Date:** 2026-12-20
- **Module:** `06-payment-saga-orchestration`

## Context

Executing a real payment spans multiple independent systems—a local customer wallet/ledger, an external Fraud/Risk engine, and an external Payment Service Provider (PSP)—where distributed two-phase commit (XA/2PC) is impossible. If a step fails midway or a pod crashes after reserving funds or capturing at the PSP, the system must reliably drive the payment either forward to completion or backward via **compensating actions** without stranding customer funds.

## Decisions

### 1. Orchestration Over Choreography for Payment State Machines
- **Decision:** Use a central durable **Orchestrator** (`PaymentSagaOrchestrator`) backed by `payment_sagas` and `saga_step_logs` rather than event-choreographed microservices.
- **Why:** Payment flows have strict ordering, regulatory auditability, and clear multi-step compensation chains (`REFUND_PSP` → `RELEASE_HOLD`). Orchestration keeps the entire state machine visible in one Kotlin enum (`SagaState`) and one queryable database table instead of scattered across 5 Kafka topics.

### 2. Explicit State Machine With Validated Transitions (`SagaState`)
```text
STARTED ──► FUNDS_RESERVED ──► FRAUD_APPROVED ──► PSP_CAPTURED ──► COMPLETED
   │              │                  │                 │
   ▼              ▼                  ▼                 ▼
FAILED    COMPENSATING_RELEASE_HOLD ◄───── COMPENSATING_REFUND_PSP
                      │
                      ▼
                   FAILED
```
- Every transition calls `state.requireValidTransition(nextState)` before persisting, making illegal jumps or post-terminal mutations impossible.

### 3. External Gateway Calls Strictly Outside Database Transactions
- **Decision:** Persist each Saga transition in its own short `TransactionTemplate(PROPAGATION_REQUIRES_NEW)` boundary, while executing `FraudCheckGateway` and `PspPaymentGateway` **outside** any database transaction.
- **Why:** Slow or timing-out third-party HTTP APIs never hold PostgreSQL row locks or exhaust HikariCP connection pools.

### 4. Strictly Idempotent Forward & Compensating Steps (`wallet_holds`)
- **Decision:** Every local wallet hold is keyed by `payment_id UNIQUE` (`wallet_holds`) with explicit status (`HELD` → `CAPTURED` or `RELEASED`).
- **Why:** Crash recovery guarantees at-least-once step execution. Re-invoking `reserveHold`, `captureHold`, or `releaseHold` during recovery safely short-circuits instead of double-holding or double-refunding a customer's wallet.

### 5. Crash Recovery via `FOR UPDATE SKIP LOCKED` Sweeper (`SagaRecoveryWorker`)
- **Decision:** Non-terminal sagas carry a lease timestamp (`next_retry_at`) indexed via a partial index `WHERE state NOT IN ('COMPLETED', 'FAILED')`.
- `SagaRecoveryWorker` claims expired leases with `FOR UPDATE SKIP LOCKED`, extends `next_retry_at` in a short commit, and resumes `orchestrator.driveToCompletion(sagaId)` cleanly across multiple service replicas.

## Alternatives Considered

- **Workflow engine (Temporal / Camunda):** Excellent choice at organizational scale when orchestrating dozens of long-running workflows (days/weeks, human approvals, signals). For a focused Spring Boot + PostgreSQL payment service, a persistent JPA state machine + `SKIP LOCKED` recovery sweeper avoids adding external cluster infrastructure while demonstrating the exact underlying mechanics.

## Verification

Verified in `SagaStateMachineTest` and `PaymentSagaIntegrationTest`:
- Legal/illegal transition enforcement and terminal state guards.
- Happy path (`RESERVE_FUNDS → FRAUD_CHECK → PSP_CAPTURE → SETTLE_LOCAL_HOLD → COMPLETED`).
- Fraud decline and PSP capture decline both compensate via `RELEASE_HOLD` and restore `available_minor`.
- Post-capture failure compensates in reverse order (`COMPENSATE_REFUND_PSP → COMPENSATE_RELEASE_HOLD → FAILED`).
- Crashed mid-flight saga in `FUNDS_RESERVED` is claimed and completed by `SagaRecoveryWorker`.
- Duplicate `reserveHold` / `releaseHold` calls remain strictly idempotent.
