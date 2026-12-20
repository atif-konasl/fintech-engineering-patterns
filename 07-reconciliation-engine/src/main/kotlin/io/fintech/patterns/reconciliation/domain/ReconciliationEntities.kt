package io.fintech.patterns.reconciliation.domain

import io.fintech.patterns.common.jpa.BaseEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Table
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

enum class SettlementFileFormat {
    CSV,
    JSONL,
}

enum class ReconciliationRunStatus {
    RUNNING,
    COMPLETED,
    FAILED,
}

enum class DiscrepancyType {
    MISSING_IN_LEDGER,
    MISSING_IN_PSP,
    AMOUNT_MISMATCH,
    CURRENCY_MISMATCH,
    DUPLICATE_SETTLEMENT,
}

@Entity
@Table(name = "internal_ledger_settlements")
class InternalLedgerSettlementEntity(
    id: UUID = UUID.randomUUID(),
    @Column(name = "external_ref", nullable = false, updatable = false, unique = true, length = 128)
    val externalRef: String,
    @Column(name = "psp_name", nullable = false, updatable = false, length = 64)
    val pspName: String,
    @Column(name = "amount_minor", nullable = false, updatable = false)
    val amountMinor: Long,
    @Column(name = "currency", nullable = false, updatable = false, length = 3)
    val currency: String,
    @Column(name = "settlement_date", nullable = false, updatable = false)
    val settlementDate: LocalDate,
    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant,
) : BaseEntity(id)

@Entity
@Table(name = "reconciliation_runs")
class ReconciliationRunEntity(
    id: UUID = UUID.randomUUID(),
    @Column(name = "psp_name", nullable = false, updatable = false, length = 64)
    val pspName: String,
    @Column(name = "settlement_date", nullable = false, updatable = false)
    val settlementDate: LocalDate,
    @Column(name = "file_checksum", nullable = false, updatable = false, unique = true, length = 64)
    val fileChecksum: String,
    @Enumerated(EnumType.STRING)
    @Column(name = "format", nullable = false, updatable = false, length = 16)
    val format: SettlementFileFormat,
    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 24)
    var status: ReconciliationRunStatus = ReconciliationRunStatus.RUNNING,
    @Column(name = "total_psp_rows", nullable = false)
    var totalPspRows: Int = 0,
    @Column(name = "matched_count", nullable = false)
    var matchedCount: Int = 0,
    @Column(name = "discrepancy_count", nullable = false)
    var discrepancyCount: Int = 0,
    @Column(name = "net_variance_minor", nullable = false)
    var netVarianceMinor: Long = 0L,
    @Column(name = "started_at", nullable = false, updatable = false)
    val startedAt: Instant,
    @Column(name = "completed_at")
    var completedAt: Instant? = null,
) : BaseEntity(id) {

    fun markCompleted(
        totalPspRows: Int,
        matchedCount: Int,
        discrepancyCount: Int,
        netVarianceMinor: Long,
        completedAt: Instant,
    ) {
        this.status = ReconciliationRunStatus.COMPLETED
        this.totalPspRows = totalPspRows
        this.matchedCount = matchedCount
        this.discrepancyCount = discrepancyCount
        this.netVarianceMinor = netVarianceMinor
        this.completedAt = completedAt
    }
}

@Entity
@Table(name = "reconciliation_discrepancies")
class ReconciliationDiscrepancyEntity(
    id: UUID = UUID.randomUUID(),
    @Column(name = "run_id", nullable = false, updatable = false)
    val runId: UUID,
    @Column(name = "external_ref", nullable = false, updatable = false, length = 128)
    val externalRef: String,
    @Enumerated(EnumType.STRING)
    @Column(name = "discrepancy_type", nullable = false, updatable = false, length = 32)
    val discrepancyType: DiscrepancyType,
    @Column(name = "ledger_amount_minor", updatable = false)
    val ledgerAmountMinor: Long? = null,
    @Column(name = "psp_amount_minor", updatable = false)
    val pspAmountMinor: Long? = null,
    @Column(name = "ledger_currency", updatable = false, length = 3)
    val ledgerCurrency: String? = null,
    @Column(name = "psp_currency", updatable = false, length = 3)
    val pspCurrency: String? = null,
    @Column(name = "details", nullable = false, updatable = false, length = 500)
    val details: String,
    @Column(name = "resolved", nullable = false)
    var resolved: Boolean = false,
    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant,
) : BaseEntity(id)
