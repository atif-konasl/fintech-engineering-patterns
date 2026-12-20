package io.fintech.patterns.outbox.service

import com.fasterxml.jackson.databind.ObjectMapper
import io.fintech.patterns.outbox.domain.PaymentNotificationEntity
import io.fintech.patterns.outbox.repository.PaymentNotificationRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.util.UUID

/**
 * Idempotent downstream event processor pairing at-least-once Outbox/Kafka delivery with
 * PostgreSQL `processed_events` deduplication for effectively-once side effects.
 */
@Service
class PaymentNotificationProcessor(
    private val notificationRepository: PaymentNotificationRepository,
    private val objectMapper: ObjectMapper,
    private val clock: Clock,
) {
    private val logger = LoggerFactory.getLogger(javaClass)

    /**
     * @return `true` if the event was processed for the first time; `false` if deduplicated as a duplicate.
     */
    @Transactional
    fun processPaymentCaptured(
        eventId: UUID,
        consumerGroup: String,
        payloadJson: String,
    ): Boolean {
        val now = clock.instant()
        val inserted = notificationRepository.tryRecordProcessedEvent(
            eventId = eventId,
            consumerGroup = consumerGroup,
            processedAt = now,
        )
        if (inserted == 0) {
            logger.info("Skipping duplicate event {} for consumer group {}", eventId, consumerGroup)
            return false
        }

        val event = objectMapper.readValue(payloadJson, PaymentCapturedEvent::class.java)
        notificationRepository.saveAndFlush(
            PaymentNotificationEntity(
                eventId = eventId,
                paymentId = event.paymentId,
                merchantId = event.merchantId,
                message = "Payment ${event.paymentId} captured for ${event.amountMinor} ${event.currency}",
                createdAt = now,
            ),
        )
        return true
    }
}
