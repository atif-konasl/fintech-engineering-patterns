package io.fintech.patterns.resilience

import io.fintech.patterns.common.test.ConcurrencyHarness
import io.fintech.patterns.common.test.RedisTestContainerConfig
import io.fintech.patterns.resilience.config.RateLimitAlgorithm
import io.fintech.patterns.resilience.psp.FlakyMockPspGateway
import io.fintech.patterns.resilience.psp.ResilientPspClient
import io.fintech.patterns.resilience.ratelimit.RateLimitingFilter
import io.fintech.patterns.resilience.ratelimit.RedisRateLimiterService
import io.github.resilience4j.circuitbreaker.CircuitBreaker
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.header
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

@SpringBootTest
@AutoConfigureMockMvc
@Import(RedisTestContainerConfig::class)
@TestPropertySource(
    properties = [
        "rate-limit.token-bucket.capacity=10",
        "rate-limit.token-bucket.refill-tokens-per-second=1.0",
        "rate-limit.sliding-window.max-requests=5",
        "rate-limit.sliding-window.window-millis=500",
        "resilience4j.circuitbreaker.instances.pspClient.wait-duration-in-open-state=200ms",
        "resilience4j.retry.instances.pspClient.wait-duration=10ms",
    ],
)
class ResilienceAndRateLimitingIntegrationTest {

    @Autowired
    private lateinit var mockMvc: MockMvc

    @Autowired
    private lateinit var rateLimiterService: RedisRateLimiterService

    @Autowired
    private lateinit var flakyMockPspGateway: FlakyMockPspGateway

    @Autowired
    private lateinit var circuitBreakerRegistry: CircuitBreakerRegistry

    @BeforeEach
    fun reset() {
        flakyMockPspGateway.reset()
        circuitBreakerRegistry.circuitBreaker(ResilientPspClient.PSP_INSTANCE).reset()
    }

    @Test
    fun `token bucket Lua script enforces exact burst capacity across 30 concurrent threads`() {
        val clientId = "burst-client-${UUID.randomUUID()}"

        val result = ConcurrencyHarness.runConcurrently(threads = 30) {
            rateLimiterService.evaluate(clientId, RateLimitAlgorithm.TOKEN_BUCKET)
        }

        val allowed = result.successes().count { it.allowed }
        val rejected = result.successes().count { !it.allowed }

        assertThat(result.failureCount).isZero()
        assertThat(allowed).isEqualTo(10)
        assertThat(rejected).isEqualTo(20)
    }

    @Test
    fun `HTTP filter enforces sliding window 429 with Retry-After and admits again after window slides`() {
        val clientId = "sw-http-${UUID.randomUUID()}"

        // 5 requests allowed in 500ms window
        repeat(5) {
            mockMvc.perform(
                get("/api/v1/psp/circuit-status")
                    .header(RateLimitingFilter.HEADER_CLIENT_ID, clientId)
                    .header(RateLimitingFilter.HEADER_ALGORITHM, "SLIDING_WINDOW"),
            )
                .andExpect(status().isOk)
                .andExpect(header().string(RateLimitingFilter.HEADER_LIMIT, "5"))
        }

        // 6th request rejected with 429 Too Many Requests + Retry-After
        mockMvc.perform(
            get("/api/v1/psp/circuit-status")
                .header(RateLimitingFilter.HEADER_CLIENT_ID, clientId)
                .header(RateLimitingFilter.HEADER_ALGORITHM, "SLIDING_WINDOW"),
        )
            .andExpect(status().isTooManyRequests)
            .andExpect(header().exists(HttpHeaders.RETRY_AFTER))
            .andExpect(header().string(RateLimitingFilter.HEADER_REMAINING, "0"))
            .andExpect(jsonPath("$.errorCode").value("RATE_LIMIT_EXCEEDED"))

        // After sliding window expires (500ms), request succeeds again
        Thread.sleep(600)
        mockMvc.perform(
            get("/api/v1/psp/circuit-status")
                .header(RateLimitingFilter.HEADER_CLIENT_ID, clientId)
                .header(RateLimitingFilter.HEADER_ALGORITHM, "SLIDING_WINDOW"),
        ).andExpect(status().isOk)
    }

    @Test
    fun `PSP endpoint retries transient 503s, ignores 422 declines, and opens circuit on sustained outage`() {
        val body = """{"amountMinor": 2500, "currency": "EUR"}"""

        // 1. Transient failure x2 -> Resilience4j retries and succeeds on 3rd attempt
        flakyMockPspGateway.faultMode = FlakyMockPspGateway.FaultMode.FailTransientTimes(AtomicInteger(2))
        mockMvc.perform(
            post("/api/v1/psp/charges")
                .header(RateLimitingFilter.HEADER_CLIENT_ID, "psp-retry-${UUID.randomUUID()}")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body),
        )
            .andExpect(status().isCreated)
            .andExpect(jsonPath("$.attemptNumber").value(3))

        // 2. Deterministic 422 business decline -> returns 422 with zero retries & keeps circuit CLOSED
        flakyMockPspGateway.reset()
        flakyMockPspGateway.faultMode = FlakyMockPspGateway.FaultMode.BusinessDecline("INVALID_IBAN", "IBAN check failed")
        mockMvc.perform(
            post("/api/v1/psp/charges")
                .header(RateLimitingFilter.HEADER_CLIENT_ID, "psp-422-${UUID.randomUUID()}")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body),
        )
            .andExpect(status().isUnprocessableEntity)
            .andExpect(jsonPath("$.errorCode").value("INVALID_IBAN"))
        assertThat(flakyMockPspGateway.invocationCount.get()).isEqualTo(1)
        assertThat(circuitBreakerRegistry.circuitBreaker(ResilientPspClient.PSP_INSTANCE).state)
            .isEqualTo(CircuitBreaker.State.CLOSED)

        // 3. Sustained PSP outage -> trips circuit OPEN -> fast-fails with 503 PSP_CIRCUIT_OPEN
        flakyMockPspGateway.reset()
        flakyMockPspGateway.faultMode = FlakyMockPspGateway.FaultMode.PermanentOutage
        repeat(2) { idx ->
            mockMvc.perform(
                post("/api/v1/psp/charges")
                    .header(RateLimitingFilter.HEADER_CLIENT_ID, "psp-outage-$idx-${UUID.randomUUID()}")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(body),
            )
        }
        assertThat(circuitBreakerRegistry.circuitBreaker(ResilientPspClient.PSP_INSTANCE).state)
            .isEqualTo(CircuitBreaker.State.OPEN)

        mockMvc.perform(
            post("/api/v1/psp/charges")
                .header(RateLimitingFilter.HEADER_CLIENT_ID, "psp-open-${UUID.randomUUID()}")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body),
        )
            .andExpect(status().isServiceUnavailable)
            .andExpect(jsonPath("$.errorCode").value("PSP_CIRCUIT_OPEN"))
    }
}
