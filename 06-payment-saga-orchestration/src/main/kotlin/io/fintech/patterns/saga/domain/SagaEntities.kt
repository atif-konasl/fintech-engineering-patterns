package io.fintech.patterns.saga.domain

import io.fintech.patterns.common.error.InsufficientFundsException
import io.fintech.patterns.common.jpa.BaseEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Table
import jakarta.persistence.Version
import java.time.Instant
import java.util.UUID

@Entity
@Table(name = "saga_wallets")
class SagaWalletEntity(
    id: UUID = UUID.randomUUID(),
    @Column(name = "owner_id", nullable = false, length = 64)
    val ownerId: String,
    @Column(name = "available_minor", nullable = false)
    var availableMinor: Long,
    @Column(name = "held_minor", nullable = false)
    var heldMinor: Long = 0L,
    @Column(name = "currency", nullable = false, updatable = false, length = 3)
    val currency: String,
    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant,
    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant = createdAt,
) : BaseEntity(id) {

    @Version
    @Column(name = "version", nullable = false)
    var version: Long = 0
        protected set

    fun reserve(amountMinor: Long, now: Instant) {
        require(amountMinor > 0L) { "Reserve amount must be positive" }
        if (availableMinor < amountMinor) {
            throw InsufficientFundsException(
                "Wallet $id has insufficient available funds: available=$availableMinor, requested=$amountMinor $currency",
            )
        }
        availableMinor = Math.subtractExact(availableMinor, amountMinor)
        heldMinor = Math.addExact(heldMinor, amountMinor)
        updatedAt = now
    }

    fun captureHold(amountMinor: Long, now: Instant) {
        require(amountMinor > 0L && heldMinor >= amountMinor) {
            "Wallet $id held balance ($heldMinor) cannot capture $amountMinor"
        }
        heldMinor = Math.subtractExact(heldMinor, amountMinor)
        updatedAt = now
    }

    fun releaseHold(amountMinor: Long, now: Instant) {
        require(amountMinor > 0L && heldMinor >= amountMinor) {
            "Wallet $id held balance ($heldMinor) cannot release $amountMinor"
        }
        heldMinor = Math.subtractExact(heldMinor, amountMinor)
        availableMinor = Math.addExact(availableMinor, amountMinor)
        updatedAt = now
    }
}

@Entity
@Table(name = "wallet_holds")
class WalletHoldEntity(
    id: UUID = UUID.randomUUID(),
    @Column(name = "payment_id", nullable = false, updatable = false, unique = true)
    val paymentId: UUID,
    @Column(name = "wallet_id", nullable = false, updatable = false)
    val walletId: UUID,
    @Column(name = "amount_minor", nullable = false, updatable = false)
    val amountMinor: Long,
    @Column(name = "currency", nullable = false, updatable = false, length = 3)
    val currency: String,
    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 24)
    var status: WalletHoldStatus = WalletHoldStatus.HELD,
    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant,
    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant = createdAt,
) : BaseEntity(id)

@Entity
@Table(name = "payment_sagas")
class PaymentSagaEntity(
    id: UUID = UUID.randomUUID(),
    @Column(name = "payment_id", nullable = false, updatable = false, unique = true)
    val paymentId: UUID,
    @Column(name = "wallet_id", nullable = false, updatable = false)
    val walletId: UUID,
    @Column(name = "amount_minor", nullable = false, updatable = false)
    val amountMinor: Long,
    @Column(name = "currency", nullable = false, updatable = false, length = 3)
    val currency: String,
    @Enumerated(EnumType.STRING)
    @Column(name = "state", nullable = false, length = 32)
    var state: SagaState = SagaState.STARTED,
    @Column(name = "psp_transaction_id", length = 128)
    var pspTransactionId: String? = null,
    @Column(name = "failure_reason", length = 500)
    var failureReason: String? = null,
    @Column(name = "retry_count", nullable = false)
    var retryCount: Int = 0,
    @Column(name = "next_retry_at", nullable = false)
    var nextRetryAt: Instant,
    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant,
    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant = createdAt,
) : BaseEntity(id) {

    @Version
    @Column(name = "version", nullable = false)
    var version: Long = 0
        protected set

    fun transitionTo(
        nextState: SagaState,
        now: Instant,
        nextRetryAt: Instant = now,
        failureReason: String? = null,
        pspTransactionId: String? = null,
    ) {
        state.requireValidTransition(nextState)
        state = nextState
        if (pspTransactionId != null) {
            this.pspTransactionId = pspTransactionId
        }
        if (failureReason != null) {
            this.failureReason = failureReason.take(500)
        }
        this.nextRetryAt = nextRetryAt
        this.updatedAt = now
    }
}

@Entity
@Table(name = "saga_step_logs")
class SagaStepLogEntity(
    id: UUID = UUID.randomUUID(),
    @Column(name = "saga_id", nullable = false, updatable = false)
    val sagaId: UUID,
    @Column(name = "step_name", nullable = false, updatable = false, length = 64)
    val stepName: String,
    @Enumerated(EnumType.STRING)
    @Column(name = "from_state", nullable = false, updatable = false, length = 32)
    val fromState: SagaState,
    @Enumerated(EnumType.STRING)
    @Column(name = "to_state", nullable = false, updatable = false, length = 32)
    val toState: SagaState,
    @Column(name = "outcome", nullable = false, updatable = false, length = 24)
    val outcome: String,
    @Column(name = "details", updatable = false, length = 500)
    val details: String? = null,
    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant,
) : BaseEntity(id)
