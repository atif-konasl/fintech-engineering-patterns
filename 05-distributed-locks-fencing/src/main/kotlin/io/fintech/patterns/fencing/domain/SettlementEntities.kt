package io.fintech.patterns.fencing.domain

import io.fintech.patterns.common.jpa.BaseEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID

enum class SettlementBatchStatus {
    OPEN,
    SETTLED,
    FAILED,
}

@Entity
@Table(name = "settlement_batches")
class SettlementBatchEntity(
    id: UUID = UUID.randomUUID(),
    @Column(name = "batch_code", nullable = false, updatable = false, unique = true, length = 64)
    val batchCode: String,
    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 24)
    var status: SettlementBatchStatus = SettlementBatchStatus.OPEN,
    @Column(name = "settled_amount_minor", nullable = false)
    var settledAmountMinor: Long = 0L,
    @Column(name = "currency", nullable = false, updatable = false, length = 3)
    val currency: String,
    @Column(name = "last_fencing_token", nullable = false)
    var lastFencingToken: Long = 0L,
    @Column(name = "updated_by", length = 64)
    var updatedBy: String? = null,
    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant,
    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant = createdAt,
) : BaseEntity(id)

@Entity
@Table(name = "settlement_audit_log")
class SettlementAuditLogEntity(
    id: UUID = UUID.randomUUID(),
    @Column(name = "batch_id", nullable = false, updatable = false)
    val batchId: UUID,
    @Column(name = "fencing_token", nullable = false, updatable = false)
    val fencingToken: Long,
    @Column(name = "worker_id", nullable = false, updatable = false, length = 64)
    val workerId: String,
    @Column(name = "action", nullable = false, updatable = false, length = 64)
    val action: String,
    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant,
) : BaseEntity(id)
