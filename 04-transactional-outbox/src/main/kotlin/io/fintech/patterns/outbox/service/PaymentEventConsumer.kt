package io.fintech.patterns.outbox.service

import com.fasterxml.jackson.databind.ObjectMapper
import org.apache.kafka.clients.consumer.ConsumerRecord
import org.springframework.beans.factory.annotation.Value
import org.springframework.kafka.annotation.KafkaListener
import org.springframework.stereotype.Component
import java.nio.charset.StandardCharsets
import java.util.UUID

@Component
class PaymentEventConsumer(
    private val processor: PaymentNotificationProcessor,
    private val objectMapper: ObjectMapper,
    @Value("\${spring.kafka.consumer.group-id:payment-notifications}")
    private val consumerGroup: String,
) {
    @KafkaListener(
        topics = ["\${outbox.payment-topic:payment.events}"],
        groupId = "\${spring.kafka.consumer.group-id:payment-notifications}",
    )
    fun onMessage(record: ConsumerRecord<String, String>) {
        val headerEventId = record.headers()
            .lastHeader(KafkaOutboxEventPublisher.HEADER_EVENT_ID)
            ?.value()
            ?.toString(StandardCharsets.UTF_8)
            ?.let(UUID::fromString)

        val eventId = headerEventId
            ?: objectMapper.readValue(record.value(), PaymentCapturedEvent::class.java).eventId

        processor.processPaymentCaptured(
            eventId = eventId,
            consumerGroup = consumerGroup,
            payloadJson = record.value(),
        )
    }
}
