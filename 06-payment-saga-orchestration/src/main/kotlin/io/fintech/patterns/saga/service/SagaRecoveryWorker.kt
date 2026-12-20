package io.fintech.patterns.saga.service

import io.fintech.patterns.saga.config.SagaProperties
import io.fintech.patterns.saga.repository.PaymentSagaRepository
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.time.Instant
import java.util.UUID

/**
 * Scheduled sweeper that recovers mid-flight or compensating sagas left behind by JVM crashes.
 *
 * Uses `FOR UPDATE SKIP LOCKED` to claim due sagas and extend their lease (`next_retry_at`)
 * inside a short transaction, then resumes orchestration strictly outside the claim transaction.
 */
@Component
class SagaRecoveryWorker(
    private val sagaRepository: PaymentSagaRepository,
    private val orchestrator: PaymentSagaOrchestrator,
    private val properties: SagaProperties,
    transactionManager: PlatformTransactionManager,
    private val clock: Clock,
) {
    private val logger = LoggerFactory.getLogger(javaClass)

    private val requiresNewTx = TransactionTemplate(transactionManager).apply {
        propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRES_NEW
    }

    @Scheduled(fixedDelayString = "\${saga.recovery-poll-ms:1000}")
    fun scheduledRecovery() {
        if (!properties.recoveryEnabled) return
        recoverStuckSagas()
    }

    fun recoverStuckSagas(now: Instant = clock.instant()): List<UUID> {
        val claimedIds: List<UUID> = requiresNewTx.execute {
            val due = sagaRepository.claimRecoverableSagas(now = now, limit = properties.recoveryBatchSize)
            due.forEach { saga ->
                saga.retryCount += 1
                saga.nextRetryAt = now.plus(properties.recoveryLease)
                saga.updatedAt = now
            }
            sagaRepository.saveAllAndFlush(due)
            due.map { it.id }
        }.orEmpty()

        claimedIds.forEach { sagaId ->
            runCatching {
                orchestrator.driveToCompletion(sagaId)
            }.onFailure { ex ->
                logger.warn("Recovery attempt failed for saga {}: {}", sagaId, ex.message)
            }
        }
        return claimedIds
    }
}
