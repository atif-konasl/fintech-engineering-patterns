package io.fintech.patterns.resilience.psp

import io.fintech.patterns.common.money.Money
import io.github.resilience4j.bulkhead.annotation.Bulkhead
import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker
import io.github.resilience4j.retry.annotation.Retry
import org.springframework.stereotype.Component
import org.springframework.stereotype.Service
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/**
 * Transient downstream PSP error (HTTP 502/503/504, socket timeout, connection reset).
 * Safe to retry with idempotency key and recorded as a Circuit Breaker failure.
 */
class PspTransientException(
    message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause)

/**
 * Deterministic PSP business rejection (HTTP 400/402/422: stolen card, invalid IBAN, insufficient funds).
 * MUST NEVER be retried and MUST NOT trip the Circuit Breaker.
 */
class PspBusinessRejectionException(
    val pspErrorCode: String,
    message: String,
) : RuntimeException(message)

data class PspChargeResult(
    val pspReference: String,
    val amountMinor: Long,
    val currency: String,
    val attemptNumber: Int,
)

interface PspUpstreamGateway {
    fun charge(idempotencyKey: String, amount: Money): PspChargeResult
}

/**
 * Configurable fault-injectable mock PSP gateway for demonstrating and testing Resilience4j behavior.
 */
@Component
class FlakyMockPspGateway : PspUpstreamGateway {
    sealed interface FaultMode {
        data object Healthy : FaultMode
        data class FailTransientTimes(val remainingFailures: AtomicInteger) : FaultMode
        data object PermanentOutage : FaultMode
        data class BusinessDecline(val code: String, val reason: String) : FaultMode
    }

    @Volatile
    var faultMode: FaultMode = FaultMode.Healthy

    val invocationCount = AtomicInteger(0)

    override fun charge(idempotencyKey: String, amount: Money): PspChargeResult {
        val attempt = invocationCount.incrementAndGet()
        when (val mode = faultMode) {
            is FaultMode.Healthy -> Unit
            is FaultMode.FailTransientTimes -> {
                if (mode.remainingFailures.getAndDecrement() > 0) {
                    throw PspTransientException("Upstream PSP 503 Service Unavailable (attempt #$attempt)")
                }
            }
            is FaultMode.PermanentOutage ->
                throw PspTransientException("Upstream PSP sustained outage (503) on attempt #$attempt")
            is FaultMode.BusinessDecline ->
                throw PspBusinessRejectionException(mode.code, mode.reason)
        }
        return PspChargeResult(
            pspReference = "psp_${UUID.randomUUID().toString().take(8)}",
            amountMinor = amount.minorUnits,
            currency = amount.currencyCode,
            attemptNumber = attempt,
        )
    }

    fun reset() {
        faultMode = FaultMode.Healthy
        invocationCount.set(0)
    }
}

/**
 * Resilience4j-protected PSP client combining Circuit Breaker, Exponential-Random-Backoff Retry,
 * and Semaphore Bulkhead.
 *
 * Configured in `application.yml` with:
 * - `circuit-breaker-aspect-order: 1`, `retry-aspect-order: 2` (Retry wraps CircuitBreaker so each
 *   retry attempt is evaluated by the CircuitBreaker and stops immediately if the breaker opens).
 * - Only [PspTransientException] is retried and counted as a circuit failure.
 * - [PspBusinessRejectionException] is never retried and never trips the circuit breaker.
 */
@Service
class ResilientPspClient(
    private val upstreamGateway: PspUpstreamGateway,
) {
    @Retry(name = PSP_INSTANCE)
    @CircuitBreaker(name = PSP_INSTANCE)
    @Bulkhead(name = PSP_INSTANCE)
    fun charge(idempotencyKey: String, amount: Money): PspChargeResult {
        require(idempotencyKey.isNotBlank()) { "idempotencyKey must not be blank" }
        amount.requirePositive()
        return upstreamGateway.charge(idempotencyKey, amount)
    }

    companion object {
        const val PSP_INSTANCE = "pspClient"
    }
}
