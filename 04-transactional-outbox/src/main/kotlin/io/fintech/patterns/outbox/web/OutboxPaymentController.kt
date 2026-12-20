package io.fintech.patterns.outbox.web

import io.fintech.patterns.common.money.Money
import io.fintech.patterns.outbox.service.OutboxPaymentService
import jakarta.validation.Valid
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.time.Instant
import java.util.UUID

data class CapturePaymentRequest(
    @field:NotBlank
    val merchantId: String,
    @field:Min(1)
    val amountMinor: Long,
    @field:Size(min = 3, max = 3)
    val currency: String,
)

data class CapturePaymentResponse(
    val paymentId: UUID,
    val outboxEventId: UUID,
    val merchantId: String,
    val amountMinor: Long,
    val currency: String,
    val createdAt: Instant,
)

@RestController
@RequestMapping("/api/v1/outbox-payments")
class OutboxPaymentController(
    private val outboxPaymentService: OutboxPaymentService,
) {
    @PostMapping
    fun capturePayment(@Valid @RequestBody request: CapturePaymentRequest): ResponseEntity<CapturePaymentResponse> {
        val result = outboxPaymentService.capturePayment(
            merchantId = request.merchantId,
            amount = Money.of(request.amountMinor, request.currency),
        )
        return ResponseEntity.status(HttpStatus.CREATED).body(
            CapturePaymentResponse(
                paymentId = result.payment.id,
                outboxEventId = result.outboxEvent.id,
                merchantId = result.payment.merchantId,
                amountMinor = result.payment.amountMinor,
                currency = result.payment.currency,
                createdAt = result.payment.createdAt,
            ),
        )
    }
}
