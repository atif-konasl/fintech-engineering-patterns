package io.fintech.patterns.ledger.domain

import io.fintech.patterns.common.jpa.BaseEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Table
import org.hibernate.annotations.Immutable
import java.time.Instant
import java.util.UUID

@Entity
@Immutable
@Table(name = "journal_entries")
class JournalEntryEntity(
    id: UUID = UUID.randomUUID(),
    @Column(name = "external_ref", nullable = false, updatable = false, unique = true, length = 128)
    val externalRef: String,
    @Column(name = "description", nullable = false, updatable = false, length = 255)
    val description: String,
    @Column(name = "reverses_entry_id", updatable = false, unique = true)
    val reversesEntryId: UUID? = null,
    @Column(name = "posted_at", nullable = false, updatable = false)
    val postedAt: Instant,
) : BaseEntity(id)
