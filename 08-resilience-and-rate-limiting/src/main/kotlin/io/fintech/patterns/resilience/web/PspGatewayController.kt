package io.fintech.patterns.resilience.web

import io.fintech.patterns.common.money.Money
import io.fintech.patterns.resilience.psp.PspBusinessRejectionException
import io.fintech.patterns.resilience.psp.PspChargeResult
import io.fintech.patterns.resilience.psp.PspTransientException
import io.fintech.patterns.resilience.psp.ResilientPspClient
import io.github.resilience4j.bulkhead.BulkheadFullException
import io.github.resilience4j.circuitbreaker.CallNotPermittedException
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry
import jakarta.validation.Valid
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import org.springframework.core.Ordered
import org.springframework.core.annotation.Order
import org.springframework.http.HttpStatus
import org.springframework.http.ProblemDetail
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.bind.annotation.RestControllerAdvice
import java.net.URI
import java.util.UUID

data class ChargeRequest(
    @field:Min(1)
    val amountMinor: Long,
    @field:Size(min = 3, max = 3)
    val currency: String,
)

data class PspHealthStatus(
    val circuitBreakerState: String,
    val failureRate: Float,
)

@RestController
@RequestMapping("/api/v1/psp")
class PspGatewayController(
    private val resilientPspClient: ResilientPspClient,
    private val circuitBreakerRegistry: CircuitBreakerRegistry,
) {
    @PostMapping("/charges")
    fun charge(
        @RequestHeader(name = "Idempotency-Key", required = false) idempotencyKey: String?,
        @Valid @RequestBody request: ChargeRequest,
    ): ResponseEntity<PspChargeResult> {
        val key = idempotencyKey?.takeIf { it.isNotBlank() } ?: UUID.randomUUID().toString()
        val result = resilientPspClient.charge(
            idempotencyKey = key,
            amount = Money.of(request.amountMinor, request.currency),
        )
        return ResponseEntity.status(HttpStatus.CREATED).body(result)
    }

    @GetMapping("/circuit-status")
    fun circuitStatus(): PspHealthStatus {
        val cb = circuitBreakerRegistry.circuitBreaker(ResilientPspClient.PSP_INSTANCE)
        return PspHealthStatus(
            circuitBreakerState = cb.state.name,
            failureRate = cb.metrics.failureRate,
        )
    }
}

@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
class ResilienceExceptionHandler {

    @ExceptionHandler(PspBusinessRejectionException::class)
    fun handleBusinessRejection(ex: PspBusinessRejectionException): ProblemDetail =
        ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_ENTITY, ex.message ?: "PSP declined payment").apply {
            type = URI.create("urn:fintech:error:psp_business_rejection")
            title = ex.pspErrorCode
            setProperty("errorCode", ex.pspErrorCode)
        }

    @ExceptionHandler(CallNotPermittedException::class)
    fun handleCircuitOpen(ex: CallNotPermittedException): ProblemDetail =
        ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, "PSP circuit breaker is OPEN; failing fast").apply {
            type = URI.create("urn:fintech:error:psp_circuit_open")
            title = "PSP_CIRCUIT_OPEN"
            setProperty("errorCode", "PSP_CIRCUIT_OPEN")
        }

    @ExceptionHandler(BulkheadFullException::class)
    fun handleBulkheadFull(ex: BulkheadFullException): ProblemDetail =
        ProblemDetail.forStatusAndDetail(HttpStatus.TOO_MANY_REQUESTS, "PSP concurrency bulkhead saturated").apply {
            type = URI.create("urn:fintech:error:psp_bulkhead_full")
            title = "PSP_BULKHEAD_FULL"
            setProperty("errorCode", "PSP_BULKHEAD_FULL")
        }

    @ExceptionHandler(PspTransientException::class)
    fun handleTransientError(ex: PspTransientException): ProblemDetail =
        ProblemDetail.forStatusAndDetail(HttpStatus.BAD_GATEWAY, ex.message ?: "Upstream PSP transient error").apply {
            type = URI.create("urn:fintech:error:psp_transient_error")
            title = "PSP_TRANSIENT_ERROR"
            setProperty("errorCode", "PSP_TRANSIENT_ERROR")
        }
}
