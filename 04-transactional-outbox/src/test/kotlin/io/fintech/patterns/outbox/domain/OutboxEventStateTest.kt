package io.fintech.patterns.outbox.domain

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant

class OutboxEventStateTest {

    private val t0 = Instant.parse("2026-12-20T12:00:00Z")

    @Test
    fun `applies exponential backoff on failures and transitions to DEAD_LETTER at maxAttempts`() {
        val event = OutboxEventEntity(
            aggregateType = "Payment",
            aggregateId = "pay-1",
            eventType = "PaymentCaptured",
            topic = "payment.events",
            payload = "{}",
            nextAttemptAt = t0,
            createdAt = t0,
        )

        event.recordFailure("broker timeout #1", now = t0, maxAttempts = 3, baseRetryDelay = Duration.ofSeconds(2))
        assertThat(event.status).isEqualTo(OutboxEventStatus.PENDING)
        assertThat(event.attempts).isEqualTo(1)
        assertThat(event.nextAttemptAt).isEqualTo(t0.plusSeconds(2))

        val t1 = t0.plusSeconds(2)
        event.recordFailure("broker timeout #2", now = t1, maxAttempts = 3, baseRetryDelay = Duration.ofSeconds(2))
        assertThat(event.status).isEqualTo(OutboxEventStatus.PENDING)
        assertThat(event.attempts).isEqualTo(2)
        assertThat(event.nextAttemptAt).isEqualTo(t1.plusSeconds(4))

        val t2 = t1.plusSeconds(4)
        event.recordFailure("broker timeout #3", now = t2, maxAttempts = 3, baseRetryDelay = Duration.ofSeconds(2))
        assertThat(event.status).isEqualTo(OutboxEventStatus.DEAD_LETTER)
        assertThat(event.attempts).isEqualTo(3)
        assertThat(event.lastError).isEqualTo("broker timeout #3")
    }

    @Test
    fun `markPublished clears lastError and sets publishedAt`() {
        val event = OutboxEventEntity(
            aggregateType = "Payment",
            aggregateId = "pay-2",
            eventType = "PaymentCaptured",
            topic = "payment.events",
            payload = "{}",
            nextAttemptAt = t0,
            createdAt = t0,
        )

        event.recordFailure("transient hiccup", now = t0, maxAttempts = 5, baseRetryDelay = Duration.ofSeconds(1))
        val publishedAt = t0.plusSeconds(5)
        event.markPublished(publishedAt)

        assertThat(event.status).isEqualTo(OutboxEventStatus.PUBLISHED)
        assertThat(event.attempts).isEqualTo(2)
        assertThat(event.lastError).isNull()
        assertThat(event.publishedAt).isEqualTo(publishedAt)
    }
}
