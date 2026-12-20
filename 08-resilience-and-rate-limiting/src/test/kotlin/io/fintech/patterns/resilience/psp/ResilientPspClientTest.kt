package io.fintech.patterns.resilience.psp

import io.fintech.patterns.common.money.Money
import io.github.resilience4j.circuitbreaker.CallNotPermittedException
import io.github.resilience4j.circuitbreaker.CircuitBreaker
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig
import io.github.resilience4j.retry.Retry
import io.github.resilience4j.retry.RetryConfig
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.time.Duration
import java.util.concurrent.atomic.AtomicInteger

class ResilientPspClientTest {

    private fun buildDecoratedCall(
        gateway: FlakyMockPspGateway,
        circuitBreaker: CircuitBreaker,
        retry: Retry,
    ): (String, Money) -> PspChargeResult = { key, amount ->
        val cbDecorated = CircuitBreaker.decorateSupplier(circuitBreaker) { gateway.charge(key, amount) }
        val retryDecorated = Retry.decorateSupplier(retry, cbDecorated)
        retryDecorated.get()
    }

    private fun newCircuitBreaker(): CircuitBreaker = CircuitBreaker.of(
        "pspClient",
        CircuitBreakerConfig.custom()
            .slidingWindowType(CircuitBreakerConfig.SlidingWindowType.COUNT_BASED)
            .slidingWindowSize(4)
            .minimumNumberOfCalls(4)
            .failureRateThreshold(50f)
            .waitDurationInOpenState(Duration.ofMillis(120))
            .permittedNumberOfCallsInHalfOpenState(2)
            .automaticTransitionFromOpenToHalfOpenEnabled(true)
            .recordExceptions(PspTransientException::class.java)
            .ignoreExceptions(PspBusinessRejectionException::class.java)
            .build(),
    )

    private fun newRetry(): Retry = Retry.of(
        "pspClient",
        RetryConfig.custom<Any>()
            .maxAttempts(3)
            .waitDuration(Duration.ofMillis(10))
            .retryExceptions(PspTransientException::class.java)
            .ignoreExceptions(PspBusinessRejectionException::class.java)
            .build(),
    )

    @Test
    fun `retries transient 503 failures and succeeds on attempt 3`() {
        val gateway = FlakyMockPspGateway().apply {
            faultMode = FlakyMockPspGateway.FaultMode.FailTransientTimes(AtomicInteger(2))
        }
        val cb = newCircuitBreaker()
        val call = buildDecoratedCall(gateway, cb, newRetry())

        val result = call("idem-retry-ok", Money.of(5_000L, "EUR"))

        assertThat(result.attemptNumber).isEqualTo(3)
        assertThat(gateway.invocationCount.get()).isEqualTo(3)
        assertThat(cb.state).isEqualTo(CircuitBreaker.State.CLOSED)
    }

    @Test
    fun `never retries 422 business rejections and never trips circuit breaker`() {
        val gateway = FlakyMockPspGateway().apply {
            faultMode = FlakyMockPspGateway.FaultMode.BusinessDecline("CARD_DECLINED", "Insufficient card funds")
        }
        val cb = newCircuitBreaker()
        val call = buildDecoratedCall(gateway, cb, newRetry())

        repeat(8) { idx ->
            assertThatThrownBy { call("idem-422-$idx", Money.of(1_000L, "USD")) }
                .isInstanceOf(PspBusinessRejectionException::class.java)
        }

        // Strictly 1 attempt per call (no retries) and circuit stays CLOSED
        assertThat(gateway.invocationCount.get()).isEqualTo(8)
        assertThat(cb.state).isEqualTo(CircuitBreaker.State.CLOSED)
    }

    @Test
    fun `trips circuit CLOSED to OPEN on outage, fails fast without calling PSP, then recovers via HALF_OPEN`() {
        val gateway = FlakyMockPspGateway().apply {
            faultMode = FlakyMockPspGateway.FaultMode.PermanentOutage
        }
        val cb = newCircuitBreaker()
        val call = buildDecoratedCall(gateway, cb, newRetry())

        // 2 outer calls x up to 3 attempts trigger >= 4 recorded transient failures -> trips OPEN
        assertThatThrownBy { call("outage-1", Money.of(1_000L, "EUR")) }
            .isInstanceOf(PspTransientException::class.java)
        assertThatThrownBy { call("outage-2", Money.of(1_000L, "EUR")) }
            .isInstanceOfAny(PspTransientException::class.java, CallNotPermittedException::class.java)

        assertThat(cb.state).isEqualTo(CircuitBreaker.State.OPEN)
        val callsBeforeFastFail = gateway.invocationCount.get()

        // While OPEN, calls fail fast without touching upstream PSP
        assertThatThrownBy { call("outage-fast-fail", Money.of(1_000L, "EUR")) }
            .isInstanceOf(CallNotPermittedException::class.java)
        assertThat(gateway.invocationCount.get()).isEqualTo(callsBeforeFastFail)

        // PSP recovers and waitDurationInOpenState elapses -> transitions HALF_OPEN -> CLOSED after 2 successes
        gateway.faultMode = FlakyMockPspGateway.FaultMode.Healthy
        Thread.sleep(160)

        call("recover-1", Money.of(1_000L, "EUR"))
        call("recover-2", Money.of(1_000L, "EUR"))

        assertThat(cb.state).isEqualTo(CircuitBreaker.State.CLOSED)
    }
}
