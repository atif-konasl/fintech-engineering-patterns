package io.fintech.patterns.outbox.service

import io.fintech.patterns.outbox.config.OutboxProperties
import io.fintech.patterns.outbox.repository.OutboxEventRepository
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant

data class RelayBatchStats(
    val claimed: Int,
    val published: Int,
    val failed: Int,
)

/**
 * Polls due `PENDING` outbox rows using `FOR UPDATE SKIP LOCKED` so multiple service replicas
 * can relay concurrently without lock contention or duplicate batch claims.
 */
@Service
class OutboxRelay(
    private val outboxEventRepository: OutboxEventRepository,
    private val eventPublisher: OutboxEventPublisher,
    private val properties: OutboxProperties,
    private val clock: Clock,
) {
    private val logger = LoggerFactory.getLogger(javaClass)

    @Scheduled(fixedDelayString = "\${outbox.poll-interval-ms:500}")
    fun scheduledPoll() {
        if (!properties.relayEnabled) return
        relayDueBatch()
    }

    @Transactional
    fun relayDueBatch(
        now: Instant = clock.instant(),
        batchSize: Int = properties.batchSize,
    ): RelayBatchStats {
        val batch = outboxEventRepository.claimDuePendingBatch(now = now, limit = batchSize)
        if (batch.isEmpty()) {
            return RelayBatchStats(claimed = 0, published = 0, failed = 0)
        }

        var published = 0
        var failed = 0

        for (event in batch) {
            try {
                eventPublisher.publish(event)
                event.markPublished(now)
                published += 1
            } catch (ex: Exception) {
                failed += 1
                event.recordFailure(
                    errorMessage = ex.message ?: ex.javaClass.simpleName,
                    now = now,
                    maxAttempts = properties.maxAttempts,
                    baseRetryDelay = properties.baseRetryDelay,
                )
                logger.warn(
                    "Failed to publish outbox event {} (attempt {}/{}): {}",
                    event.id,
                    event.attempts,
                    properties.maxAttempts,
                    event.lastError,
                )
            }
        }

        outboxEventRepository.saveAllAndFlush(batch)
        return RelayBatchStats(claimed = batch.size, published = published, failed = failed)
    }
}
