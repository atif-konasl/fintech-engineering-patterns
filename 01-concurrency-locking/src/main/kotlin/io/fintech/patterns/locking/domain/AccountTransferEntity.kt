package io.fintech.patterns.locking.domain

import io.fintech.patterns.common.jpa.BaseEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID

@Entity
@Table(name = "account_transfers")
class AccountTransferEntity(
    id: UUID = UUID.randomUUID(),
    @Column(name = "from_account_id", nullable = false, updatable = false)
    val fromAccountId: UUID,
    @Column(name = "to_account_id", nullable = false, updatable = false)
    val toAccountId: UUID,
    @Column(name = "amount_minor", nullable = false, updatable = false)
    val amountMinor: Long,
    @Column(name = "currency", nullable = false, updatable = false, length = 3)
    val currency: String,
    @Column(name = "strategy", nullable = false, updatable = false, length = 32)
    val strategy: String,
    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant,
) : BaseEntity(id)
