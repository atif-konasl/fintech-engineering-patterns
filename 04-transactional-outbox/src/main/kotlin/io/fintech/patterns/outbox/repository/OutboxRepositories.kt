package io.fintech.patterns.outbox.repository

import io.fintech.patterns.outbox.domain.OutboxEventEntity
import io.fintech.patterns.outbox.domain.OutboxPaymentEntity
import io.fintech.patterns.outbox.domain.PaymentNotificationEntity
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant
import java.util.UUID

interface OutboxPaymentRepository : JpaRepository<OutboxPaymentEntity, UUID>

interface OutboxEventRepository : JpaRepository<OutboxEventEntity, UUID> {

    @Query(
        value = """
            SELECT * FROM outbox_events
            WHERE status = 'PENDING'
              AND next_attempt_at <= :now
            ORDER BY next_attempt_at ASC, created_at ASC, id ASC
            LIMIT :limit
            FOR UPDATE SKIP LOCKED
        """,
        nativeQuery = true,
    )
    fun claimDuePendingBatch(
        @Param("now") now: Instant,
        @Param("limit") limit: Int,
    ): List<OutboxEventEntity>
}

interface PaymentNotificationRepository : JpaRepository<PaymentNotificationEntity, UUID> {
    fun findByPaymentId(paymentId: UUID): List<PaymentNotificationEntity>

    /**
     * Atomically records `(event_id, consumer_group)` in `processed_events`.
     *
     * @return `1` if this event has never been processed by this consumer group; `0` on duplicate redelivery.
     */
    @Modifying
    @Query(
        value = """
            INSERT INTO processed_events (event_id, consumer_group, processed_at)
            VALUES (:eventId, :consumerGroup, :processedAt)
            ON CONFLICT (event_id, consumer_group) DO NOTHING
        """,
        nativeQuery = true,
    )
    fun tryRecordProcessedEvent(
        @Param("eventId") eventId: UUID,
        @Param("consumerGroup") consumerGroup: String,
        @Param("processedAt") processedAt: Instant,
    ): Int
}
