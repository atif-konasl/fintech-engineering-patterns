package io.fintech.patterns.idempotency.domain

import io.fintech.patterns.common.jpa.BaseEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID

enum class PaymentStatus {
    CAPTURED,
    FAILED,
}

@Entity
@Table(name = "payments")
class PaymentEntity(
    id: UUID = UUID.randomUUID(),
    @Column(name = "merchant_id", nullable = false, updatable = false, length = 64)
    val merchantId: String,
    @Column(name = "idempotency_key", nullable = false, updatable = false, length = 128)
    val idempotencyKey: String,
    @Column(name = "source_account", nullable = false, updatable = false, length = 64)
    val sourceAccount: String,
    @Column(name = "destination_account", nullable = false, updatable = false, length = 64)
    val destinationAccount: String,
    @Column(name = "amount_minor", nullable = false, updatable = false)
    val amountMinor: Long,
    @Column(name = "currency", nullable = false, updatable = false, length = 3)
    val currency: String,
    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 24)
    val status: PaymentStatus = PaymentStatus.CAPTURED,
    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant,
) : BaseEntity(id)
