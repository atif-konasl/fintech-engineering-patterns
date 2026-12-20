package io.fintech.patterns.reconciliation.repository

import io.fintech.patterns.reconciliation.domain.InternalLedgerSettlementEntity
import io.fintech.patterns.reconciliation.domain.ReconciliationDiscrepancyEntity
import io.fintech.patterns.reconciliation.domain.ReconciliationRunEntity
import org.springframework.data.jpa.repository.JpaRepository
import java.util.UUID

interface InternalLedgerSettlementRepository : JpaRepository<InternalLedgerSettlementEntity, UUID>

interface ReconciliationRunRepository : JpaRepository<ReconciliationRunEntity, UUID> {
    fun findByFileChecksum(fileChecksum: String): ReconciliationRunEntity?
}

interface ReconciliationDiscrepancyRepository : JpaRepository<ReconciliationDiscrepancyEntity, UUID> {
    fun findAllByRunIdOrderByCreatedAtAscExternalRefAsc(runId: UUID): List<ReconciliationDiscrepancyEntity>
}
