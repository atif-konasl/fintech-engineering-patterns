package io.fintech.patterns.idempotency.web

import io.fintech.patterns.idempotency.service.CreatePaymentCommand
import io.fintech.patterns.idempotency.service.PaymentService
import jakarta.servlet.http.HttpServletRequest
import jakarta.validation.Valid
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

data class CreatePaymentRequest(
    @field:NotBlank
    val sourceAccount: String,
    @field:NotBlank
    val destinationAccount: String,
    @field:Min(1)
    val amountMinor: Long,
    @field:Size(min = 3, max = 3)
    val currency: String,
)

@RestController
@RequestMapping("/api/v1/payments")
class PaymentController(
    private val paymentService: PaymentService,
) {
    @PostMapping(produces = [MediaType.APPLICATION_JSON_VALUE])
    fun createPayment(
        @RequestHeader("X-Merchant-Id") merchantId: String,
        @RequestHeader("Idempotency-Key") idempotencyKey: String,
        @Valid @RequestBody request: CreatePaymentRequest,
        servletRequest: HttpServletRequest,
    ): ResponseEntity<String> {
        val result = paymentService.createPaymentIdempotently(
            merchantId = merchantId,
            idempotencyKey = idempotencyKey,
            command = CreatePaymentCommand(
                sourceAccount = request.sourceAccount,
                destinationAccount = request.destinationAccount,
                amountMinor = request.amountMinor,
                currency = request.currency.uppercase(),
            ),
            httpMethod = servletRequest.method,
            path = servletRequest.requestURI,
        )

        return ResponseEntity.status(result.statusCode)
            .contentType(MediaType.APPLICATION_JSON)
            .header(HEADER_IDEMPOTENCY_REPLAYED, result.replayed.toString())
            .body(result.responseBodyJson)
    }

    companion object {
        const val HEADER_IDEMPOTENCY_REPLAYED = "Idempotency-Replayed"
    }
}
