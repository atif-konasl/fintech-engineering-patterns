package io.fintech.patterns.outbox.service

import io.fintech.patterns.outbox.domain.OutboxEventEntity
import org.apache.kafka.clients.producer.ProducerRecord
import org.springframework.kafka.core.KafkaTemplate
import org.springframework.stereotype.Component
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

interface OutboxEventPublisher {
    fun publish(event: OutboxEventEntity)
}

@Component
class KafkaOutboxEventPublisher(
    private val kafkaTemplate: KafkaTemplate<String, String>,
) : OutboxEventPublisher {

    override fun publish(event: OutboxEventEntity) {
        // Key by aggregateId so all events for the same payment land on the same Kafka partition in order
        val record = ProducerRecord(event.topic, event.aggregateId, event.payload).apply {
            headers().add(HEADER_EVENT_ID, event.id.toString().toByteArray(StandardCharsets.UTF_8))
            headers().add(HEADER_EVENT_TYPE, event.eventType.toByteArray(StandardCharsets.UTF_8))
            headers().add(HEADER_AGGREGATE_TYPE, event.aggregateType.toByteArray(StandardCharsets.UTF_8))
        }
        kafkaTemplate.send(record).get(PUBLISH_TIMEOUT_SECONDS, TimeUnit.SECONDS)
    }

    companion object {
        const val HEADER_EVENT_ID = "X-Event-Id"
        const val HEADER_EVENT_TYPE = "X-Event-Type"
        const val HEADER_AGGREGATE_TYPE = "X-Aggregate-Type"
        private const val PUBLISH_TIMEOUT_SECONDS = 5L
    }
}
