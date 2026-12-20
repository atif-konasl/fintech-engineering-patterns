package io.fintech.patterns.outbox.service

import com.fasterxml.jackson.databind.ObjectMapper
import io.fintech.patterns.common.money.Money
import io.fintech.patterns.outbox.config.OutboxProperties
import io.fintech.patterns.outbox.domain.OutboxEventEntity
import io.fintech.patterns.outbox.domain.OutboxPaymentEntity
import io.fintech.patterns.outbox.repository.OutboxEventRepository
import io.fintech.patterns.outbox.repository.OutboxPaymentRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.util.UUID

data class CapturePaymentResult(
    val payment: OutboxPaymentEntity,
    val outboxEvent: OutboxEventEntity,
)

/**
 * Eliminates the PostgreSQL-vs-Kafka dual-write bug by persisting both the business entity
 * ([OutboxPaymentEntity]) and its integration event ([OutboxEventEntity]) in a single ACID transaction.
 */
@Service
class OutboxPaymentService(
    private val paymentRepository: OutboxPaymentRepository,
    private val outboxEventRepository: OutboxEventRepository,
    private val objectMapper: ObjectMapper,
    private val properties: OutboxProperties,
    private val clock: Clock,
) {
    @Transactional
    fun capturePayment(
        merchantId: String,
        amount: Money,
    ): CapturePaymentResult {
        require(merchantId.isNotBlank()) { "merchantId must not be blank" }
        amount.requirePositive()

        val now = clock.instant()
        val payment = paymentRepository.save(
            OutboxPaymentEntity(
                merchantId = merchantId,
                amountMinor = amount.minorUnits,
                currency = amount.currencyCode,
                createdAt = now,
            ),
        )

        val eventId = UUID.randomUUID()
        val eventPayload = PaymentCapturedEvent(
            eventId = eventId,
            paymentId = payment.id,
            merchantId = payment.merchantId,
            amountMinor = payment.amountMinor,
            currency = payment.currency,
            occurredAt = now,
        )

        val outboxEvent = outboxEventRepository.saveAndFlush(
            OutboxEventEntity(
                id = eventId,
                aggregateType = "Payment",
                aggregateId = payment.id.toString(),
                eventType = "PaymentCaptured",
                topic = properties.paymentTopic,
                payload = objectMapper.writeValueAsString(eventPayload),
                nextAttemptAt = now,
                createdAt = now,
            ),
        )

        return CapturePaymentResult(payment = payment, outboxEvent = outboxEvent)
    }
}
