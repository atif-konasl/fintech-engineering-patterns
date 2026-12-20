rootProject.name = "fintech-engineering-patterns"

include(
    "common",
    "01-concurrency-locking",
    "02-idempotent-payments",
    "03-double-entry-ledger",
    "04-transactional-outbox",
    "05-distributed-locks-fencing",
    "06-payment-saga-orchestration",
    "07-reconciliation-engine",
    "08-resilience-and-rate-limiting",
)
