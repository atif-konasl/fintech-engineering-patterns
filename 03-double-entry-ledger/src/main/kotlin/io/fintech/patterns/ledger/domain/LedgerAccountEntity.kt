package io.fintech.patterns.ledger.domain

import io.fintech.patterns.common.jpa.BaseEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Table
import org.hibernate.annotations.Immutable
import java.time.Instant
import java.util.UUID

@Entity
@Immutable
@Table(name = "ledger_accounts")
class LedgerAccountEntity(
    id: UUID = UUID.randomUUID(),
    @Column(name = "code", nullable = false, updatable = false, unique = true, length = 64)
    val code: String,
    @Column(name = "name", nullable = false, updatable = false, length = 128)
    val name: String,
    @Enumerated(EnumType.STRING)
    @Column(name = "account_type", nullable = false, updatable = false, length = 24)
    val accountType: AccountType,
    @Column(name = "currency", nullable = false, updatable = false, length = 3)
    val currency: String,
    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant,
) : BaseEntity(id)
