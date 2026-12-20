package io.fintech.patterns.outbox.domain

import io.fintech.patterns.common.jpa.BaseEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Table
import java.time.Duration
import java.time.Instant
import java.util.UUID

enum class OutboxPaymentStatus {
    CAPTURED,
}

@Entity
@Table(name = "outbox_payments")
class OutboxPaymentEntity(
    id: UUID = UUID.randomUUID(),
    @Column(name = "merchant_id", nullable = false, updatable = false, length = 64)
    val merchantId: String,
    @Column(name = "amount_minor", nullable = false, updatable = false)
    val amountMinor: Long,
    @Column(name = "currency", nullable = false, updatable = false, length = 3)
    val currency: String,
    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 24)
    val status: OutboxPaymentStatus = OutboxPaymentStatus.CAPTURED,
    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant,
) : BaseEntity(id)

enum class OutboxEventStatus {
    PENDING,
    PUBLISHED,
    DEAD_LETTER,
}

@Entity
@Table(name = "outbox_events")
class OutboxEventEntity(
    id: UUID = UUID.randomUUID(),
    @Column(name = "aggregate_type", nullable = false, updatable = false, length = 64)
    val aggregateType: String,
    @Column(name = "aggregate_id", nullable = false, updatable = false, length = 64)
    val aggregateId: String,
    @Column(name = "event_type", nullable = false, updatable = false, length = 64)
    val eventType: String,
    @Column(name = "topic", nullable = false, updatable = false, length = 128)
    val topic: String,
    @Column(name = "payload", nullable = false, updatable = false, columnDefinition = "TEXT")
    val payload: String,
    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 24)
    var status: OutboxEventStatus = OutboxEventStatus.PENDING,
    @Column(name = "attempts", nullable = false)
    var attempts: Int = 0,
    @Column(name = "last_error", columnDefinition = "TEXT")
    var lastError: String? = null,
    @Column(name = "next_attempt_at", nullable = false)
    var nextAttemptAt: Instant,
    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant,
    @Column(name = "published_at")
    var publishedAt: Instant? = null,
) : BaseEntity(id) {

    fun markPublished(now: Instant) {
        status = OutboxEventStatus.PUBLISHED
        attempts += 1
        lastError = null
        publishedAt = now
    }

    /**
     * Records a broker publish failure with capped exponential backoff (`baseDelay * 2^(attempts-1)`).
     * Once [maxAttempts] is reached, transitions to [OutboxEventStatus.DEAD_LETTER] so poison events
     * do not starve healthy outbox rows.
     */
    fun recordFailure(
        errorMessage: String,
        now: Instant,
        maxAttempts: Int,
        baseRetryDelay: Duration,
    ) {
        attempts += 1
        lastError = errorMessage.take(2_000)
        if (attempts >= maxAttempts) {
            status = OutboxEventStatus.DEAD_LETTER
        } else {
            val multiplier = 1L shl (attempts - 1).coerceAtMost(8)
            val delaySeconds = (baseRetryDelay.toMillis() * multiplier).coerceAtMost(MAX_BACKOFF_MS)
            nextAttemptAt = now.plusMillis(delaySeconds)
        }
    }

    companion object {
        private const val MAX_BACKOFF_MS = 300_000L // 5 minutes cap
    }
}

@Entity
@Table(name = "payment_notifications")
class PaymentNotificationEntity(
    id: UUID = UUID.randomUUID(),
    @Column(name = "event_id", nullable = false, updatable = false, unique = true)
    val eventId: UUID,
    @Column(name = "payment_id", nullable = false, updatable = false)
    val paymentId: UUID,
    @Column(name = "merchant_id", nullable = false, updatable = false, length = 64)
    val merchantId: String,
    @Column(name = "message", nullable = false, updatable = false, length = 255)
    val message: String,
    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant,
) : BaseEntity(id)
