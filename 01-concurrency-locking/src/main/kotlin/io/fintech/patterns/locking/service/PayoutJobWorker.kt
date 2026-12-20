package io.fintech.patterns.locking.service

import io.fintech.patterns.locking.repository.PayoutJobRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.util.UUID

/**
 * Multi-worker payout job processor backed by PostgreSQL `FOR UPDATE SKIP LOCKED`.
 *
 * Multiple concurrent worker instances can poll the same table without blocking each other
 * and without ever claiming the same job twice.
 */
@Service
class PayoutJobWorker(
    private val payoutJobRepository: PayoutJobRepository,
    private val clock: Clock,
) {
    @Transactional
    fun claimAndCompleteBatch(
        workerId: String,
        batchSize: Int = 10,
        onJobProcessing: (UUID) -> Unit = {},
    ): List<UUID> {
        require(batchSize > 0) { "batchSize must be > 0" }
        val claimed = payoutJobRepository.claimPendingBatch(batchSize)
        if (claimed.isEmpty()) {
            return emptyList()
        }

        val now = clock.instant()
        claimed.forEach { job ->
            onJobProcessing(job.id)
            job.markCompleted(worker = workerId, now = now)
        }
        payoutJobRepository.saveAllAndFlush(claimed)
        return claimed.map { it.id }
    }
}
