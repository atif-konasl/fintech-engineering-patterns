package io.fintech.patterns.idempotency.domain

import io.fintech.patterns.common.jpa.BaseEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID

enum class IdempotencyStatus {
    IN_PROGRESS,
    COMPLETED,
}

@Entity
@Table(name = "idempotency_records")
class IdempotencyRecordEntity(
    id: UUID = UUID.randomUUID(),
    @Column(name = "merchant_id", nullable = false, updatable = false, length = 64)
    val merchantId: String,
    @Column(name = "idempotency_key", nullable = false, updatable = false, length = 128)
    val idempotencyKey: String,
    @Column(name = "request_hash", nullable = false, updatable = false, length = 64)
    val requestHash: String,
    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 24)
    var status: IdempotencyStatus = IdempotencyStatus.IN_PROGRESS,
    @Column(name = "response_status")
    var responseStatus: Int? = null,
    @Column(name = "response_body", columnDefinition = "TEXT")
    var responseBody: String? = null,
    @Column(name = "locked_until", nullable = false)
    var lockedUntil: Instant,
    @Column(name = "expires_at", nullable = false)
    val expiresAt: Instant,
    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant,
    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant = createdAt,
) : BaseEntity(id) {

    fun markCompleted(httpStatus: Int, bodyJson: String, now: Instant) {
        status = IdempotencyStatus.COMPLETED
        responseStatus = httpStatus
        responseBody = bodyJson
        updatedAt = now
    }

    fun reclaimLock(newLockedUntil: Instant, now: Instant) {
        lockedUntil = newLockedUntil
        updatedAt = now
    }
}
