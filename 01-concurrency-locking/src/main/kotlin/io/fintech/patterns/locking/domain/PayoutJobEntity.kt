package io.fintech.patterns.locking.domain

import io.fintech.patterns.common.jpa.BaseEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID

enum class PayoutJobStatus {
    PENDING,
    PROCESSING,
    COMPLETED,
    FAILED,
}

@Entity
@Table(name = "payout_jobs")
class PayoutJobEntity(
    id: UUID = UUID.randomUUID(),
    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 24)
    var status: PayoutJobStatus = PayoutJobStatus.PENDING,
    @Column(name = "payload", nullable = false, columnDefinition = "TEXT")
    val payload: String,
    @Column(name = "worker_id", length = 64)
    var workerId: String? = null,
    @Column(name = "attempts", nullable = false)
    var attempts: Int = 0,
    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant,
    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant = createdAt,
) : BaseEntity(id) {

    fun markCompleted(worker: String, now: Instant) {
        status = PayoutJobStatus.COMPLETED
        workerId = worker
        attempts += 1
        updatedAt = now
    }
}
