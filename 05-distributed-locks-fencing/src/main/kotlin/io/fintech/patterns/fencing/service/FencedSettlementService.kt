package io.fintech.patterns.fencing.service

import io.fintech.patterns.common.error.ResourceNotFoundException
import io.fintech.patterns.common.error.StaleFencingTokenException
import io.fintech.patterns.common.money.CurrencyMismatchException
import io.fintech.patterns.common.money.Money
import io.fintech.patterns.fencing.domain.SettlementAuditLogEntity
import io.fintech.patterns.fencing.domain.SettlementBatchEntity
import io.fintech.patterns.fencing.domain.SettlementBatchStatus
import io.fintech.patterns.fencing.repository.SettlementAuditLogRepository
import io.fintech.patterns.fencing.repository.SettlementBatchRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Duration
import java.util.UUID

@Service
class FencedSettlementService(
    private val batchRepository: SettlementBatchRepository,
    private val auditLogRepository: SettlementAuditLogRepository,
    private val lockService: RedisFencedLockService,
    private val clock: Clock,
) {
    @Transactional
    fun createBatch(batchCode: String, currency: String): SettlementBatchEntity {
        val normalizedCurrency = Money.zero(currency).currencyCode
        return batchRepository.saveAndFlush(
            SettlementBatchEntity(
                batchCode = batchCode,
                currency = normalizedCurrency,
                createdAt = clock.instant(),
            ),
        )
    }

    @Transactional(readOnly = true)
    fun getBatch(batchId: UUID): SettlementBatchEntity =
        batchRepository.findById(batchId)
            .orElseThrow { ResourceNotFoundException("Settlement batch $batchId not found") }

    /**
     * Acquires a Redis fenced lock outside the DB transaction, then commits the guarded PostgreSQL
     * write using the issued fencing token.
     */
    fun settleBatchUnderLock(
        batchId: UUID,
        settledAmount: Money,
        workerId: String,
        lockTtl: Duration = RedisFencedLockService.DEFAULT_LOCK_TTL,
        beforeStorageWrite: (FencedLockLease) -> Unit = {},
    ): SettlementBatchEntity =
        lockService.withFencedLock(resourceKey = "settlement-batch:$batchId", ttl = lockTtl) { lease ->
            beforeStorageWrite(lease)
            applyFencedSettlement(
                batchId = batchId,
                settledAmount = settledAmount,
                workerId = workerId,
                fencingToken = lease.fencingToken,
            )
        }

    /**
     * Commits a settlement update only if PostgreSQL confirms `last_fencing_token < fencingToken`.
     * Rejects stale tokens with [StaleFencingTokenException].
     */
    @Transactional
    fun applyFencedSettlement(
        batchId: UUID,
        settledAmount: Money,
        workerId: String,
        fencingToken: Long,
    ): SettlementBatchEntity {
        settledAmount.requirePositive()
        require(fencingToken > 0L) { "fencingToken must be > 0" }
        require(workerId.isNotBlank()) { "workerId must not be blank" }

        val existing = batchRepository.findById(batchId)
            .orElseThrow { ResourceNotFoundException("Settlement batch $batchId not found") }
        if (existing.currency != settledAmount.currencyCode) {
            throw CurrencyMismatchException(existing.currency, settledAmount.currencyCode)
        }

        val now = clock.instant()
        val updatedRows = batchRepository.updateWithFencingToken(
            id = batchId,
            status = SettlementBatchStatus.SETTLED.name,
            settledAmountMinor = settledAmount.minorUnits,
            fencingToken = fencingToken,
            workerId = workerId,
            updatedAt = now,
        )

        if (updatedRows == 0) {
            val current = batchRepository.findById(batchId).orElseThrow()
            throw StaleFencingTokenException(
                "Rejected stale fencing token $fencingToken from worker '$workerId' for batch $batchId " +
                    "(current last_fencing_token=${current.lastFencingToken}, updatedBy=${current.updatedBy})",
            )
        }

        auditLogRepository.saveAndFlush(
            SettlementAuditLogEntity(
                batchId = batchId,
                fencingToken = fencingToken,
                workerId = workerId,
                action = "SETTLED:${settledAmount.minorUnits}:${settledAmount.currencyCode}",
                createdAt = now,
            ),
        )

        return batchRepository.findById(batchId).orElseThrow()
    }
}
