package io.fintech.patterns.outbox.service

import java.time.Instant
import java.util.UUID

data class PaymentCapturedEvent(
    val eventId: UUID,
    val paymentId: UUID,
    val merchantId: String,
    val amountMinor: Long,
    val currency: String,
    val occurredAt: Instant,
)
