package io.fintech.patterns.idempotency.service

import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

@Component
class IdempotencyCleanupJob(
    private val idempotencyService: IdempotencyService,
) {
    private val logger = LoggerFactory.getLogger(javaClass)

    @Scheduled(fixedDelayString = "\${idempotency.cleanup-interval-ms:3600000}")
    fun purgeExpiredKeys(): Int {
        val deleted = idempotencyService.cleanupExpired()
        if (deleted > 0) {
            logger.info("Purged {} expired idempotency records", deleted)
        }
        return deleted
    }
}
