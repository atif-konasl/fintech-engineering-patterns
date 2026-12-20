package io.fintech.patterns.idempotency

import com.fasterxml.jackson.databind.ObjectMapper
import io.fintech.patterns.common.error.UnprocessableEntityException
import io.fintech.patterns.common.test.ConcurrencyHarness
import io.fintech.patterns.common.test.PostgresTestContainerConfig
import io.fintech.patterns.idempotency.domain.IdempotencyRecordEntity
import io.fintech.patterns.idempotency.domain.IdempotencyStatus
import io.fintech.patterns.idempotency.repository.IdempotencyRecordRepository
import io.fintech.patterns.idempotency.repository.PaymentRepository
import io.fintech.patterns.idempotency.service.CreatePaymentCommand
import io.fintech.patterns.idempotency.service.IdempotencyCleanupJob
import io.fintech.patterns.idempotency.service.IdempotencyInProgressException
import io.fintech.patterns.idempotency.service.PaymentResponse
import io.fintech.patterns.idempotency.service.PaymentService
import io.fintech.patterns.idempotency.service.RequestFingerprintService
import io.fintech.patterns.idempotency.web.PaymentController
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.header
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.time.Clock
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@SpringBootTest
@AutoConfigureMockMvc
@Import(PostgresTestContainerConfig::class)
class IdempotentPaymentsIntegrationTest {

    @Autowired
    private lateinit var mockMvc: MockMvc

    @Autowired
    private lateinit var objectMapper: ObjectMapper

    @Autowired
    private lateinit var paymentService: PaymentService

    @Autowired
    private lateinit var requestFingerprintService: RequestFingerprintService

    @Autowired
    private lateinit var paymentRepository: PaymentRepository

    @Autowired
    private lateinit var idempotencyRecordRepository: IdempotencyRecordRepository

    @Autowired
    private lateinit var cleanupJob: IdempotencyCleanupJob

    @Autowired
    private lateinit var clock: Clock

    @BeforeEach
    fun cleanUp() {
        paymentRepository.deleteAllInBatch()
        idempotencyRecordRepository.deleteAllInBatch()
    }

    @Test
    fun `first request creates payment and retry replays identical response with Idempotency-Replayed header`() {
        val body = """
            {
              "sourceAccount": "src-100",
              "destinationAccount": "dst-200",
              "amountMinor": 15000,
              "currency": "EUR"
            }
        """.trimIndent()

        val firstResponse = mockMvc.perform(
            post("/api/v1/payments")
                .header("X-Merchant-Id", "merchant-eu-1")
                .header("Idempotency-Key", "pay-key-001")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body),
        )
            .andExpect(status().isCreated)
            .andExpect(header().string(PaymentController.HEADER_IDEMPOTENCY_REPLAYED, "false"))
            .andExpect(jsonPath("$.amountMinor").value(15000))
            .andExpect(jsonPath("$.status").value("CAPTURED"))
            .andReturn()
            .response
            .contentAsString

        val replayedResponse = mockMvc.perform(
            post("/api/v1/payments")
                .header("X-Merchant-Id", "merchant-eu-1")
                .header("Idempotency-Key", "pay-key-001")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body),
        )
            .andExpect(status().isCreated)
            .andExpect(header().string(PaymentController.HEADER_IDEMPOTENCY_REPLAYED, "true"))
            .andReturn()
            .response
            .contentAsString

        assertThat(replayedResponse).isEqualTo(firstResponse)
        assertThat(paymentRepository.count()).isEqualTo(1)
    }

    @Test
    fun `reusing Idempotency-Key with modified payload returns 422 and never creates a second payment`() {
        val originalBody = """
            {
              "sourceAccount": "src-100",
              "destinationAccount": "dst-200",
              "amountMinor": 15000,
              "currency": "EUR"
            }
        """.trimIndent()

        val tamperedBody = """
            {
              "sourceAccount": "src-100",
              "destinationAccount": "dst-200",
              "amountMinor": 99999,
              "currency": "EUR"
            }
        """.trimIndent()

        mockMvc.perform(
            post("/api/v1/payments")
                .header("X-Merchant-Id", "merchant-eu-1")
                .header("Idempotency-Key", "pay-key-tamper")
                .contentType(MediaType.APPLICATION_JSON)
                .content(originalBody),
        ).andExpect(status().isCreated)

        mockMvc.perform(
            post("/api/v1/payments")
                .header("X-Merchant-Id", "merchant-eu-1")
                .header("Idempotency-Key", "pay-key-tamper")
                .contentType(MediaType.APPLICATION_JSON)
                .content(tamperedBody),
        )
            .andExpect(status().isUnprocessableEntity)
            .andExpect(jsonPath("$.errorCode").value("IDEMPOTENCY_KEY_PAYLOAD_MISMATCH"))

        assertThat(paymentRepository.count()).isEqualTo(1)
    }

    @Test
    fun `20 concurrent identical requests create strictly one payment`() {
        val command = CreatePaymentCommand(
            sourceAccount = "src-concurrent",
            destinationAccount = "dst-concurrent",
            amountMinor = 25_000L,
            currency = "USD",
        )

        val result = ConcurrencyHarness.runConcurrently(threads = 20) {
            paymentService.createPaymentIdempotently(
                merchantId = "merchant-race",
                idempotencyKey = "same-millisecond-key",
                command = command,
            )
        }

        val freshExecutions = result.successes().filter { !it.replayed }
        val replayedExecutions = result.successes().filter { it.replayed }
        val inFlightConflicts = result.failuresOf<IdempotencyInProgressException>()

        // Strictly one thread executes the payment; every other thread either sees 409 IN_PROGRESS or replays the result
        assertThat(freshExecutions).hasSize(1)
        assertThat(freshExecutions.size + replayedExecutions.size + inFlightConflicts.size).isEqualTo(20)
        assertThat(paymentRepository.count()).isEqualTo(1)

        val paymentIds = result.successes()
            .map { objectMapper.readValue(it.responseBodyJson, PaymentResponse::class.java).paymentId }
            .toSet()
        assertThat(paymentIds).hasSize(1)
    }

    @Test
    fun `concurrent in-flight request returns 409 Conflict with Retry-After header`() {
        val claimAcquired = CountDownLatch(1)
        val allowFinish = CountDownLatch(1)
        val command = CreatePaymentCommand("src-1", "dst-2", 5_000L, "USD")
        val executor = Executors.newSingleThreadExecutor()

        try {
            val firstCall = executor.submit<Any> {
                paymentService.createPaymentIdempotently(
                    merchantId = "merchant-inflight",
                    idempotencyKey = "key-inflight",
                    command = command,
                    onClaimAcquired = {
                        claimAcquired.countDown()
                        allowFinish.await(5, TimeUnit.SECONDS)
                    },
                )
            }

            assertThat(claimAcquired.await(5, TimeUnit.SECONDS)).isTrue()

            mockMvc.perform(
                post("/api/v1/payments")
                    .header("X-Merchant-Id", "merchant-inflight")
                    .header("Idempotency-Key", "key-inflight")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(objectMapper.writeValueAsString(command)),
            )
                .andExpect(status().isConflict)
                .andExpect(header().string(HttpHeaders.RETRY_AFTER, "1"))
                .andExpect(jsonPath("$.errorCode").value("IDEMPOTENCY_CONFLICT"))

            allowFinish.countDown()
            firstCall.get(5, TimeUnit.SECONDS)
            assertThat(paymentRepository.count()).isEqualTo(1)
        } finally {
            allowFinish.countDown()
            executor.shutdownNow()
        }
    }

    @Test
    fun `same Idempotency-Key is isolated across different merchants`() {
        val command = CreatePaymentCommand("src-1", "dst-2", 1_000L, "USD")

        val resA = paymentService.createPaymentIdempotently("merchant-A", "shared-key", command)
        val resB = paymentService.createPaymentIdempotently("merchant-B", "shared-key", command)

        val idA = objectMapper.readValue(resA.responseBodyJson, PaymentResponse::class.java).paymentId
        val idB = objectMapper.readValue(resB.responseBodyJson, PaymentResponse::class.java).paymentId

        assertThat(resA.replayed).isFalse()
        assertThat(resB.replayed).isFalse()
        assertThat(idA).isNotEqualTo(idB)
        assertThat(paymentRepository.count()).isEqualTo(2)
    }

    @Test
    fun `expired IN_PROGRESS lock from crashed worker is reclaimed safely on retry`() {
        val command = CreatePaymentCommand("src-1", "dst-2", 7_500L, "EUR")
        val hash = requestFingerprintService.fingerprint("POST", "/api/v1/payments", command)
        val now = clock.instant()

        // Simulate a node that inserted an IN_PROGRESS claim and crashed before finishing
        idempotencyRecordRepository.saveAndFlush(
            IdempotencyRecordEntity(
                merchantId = "merchant-crash",
                idempotencyKey = "stuck-key",
                requestHash = hash,
                status = IdempotencyStatus.IN_PROGRESS,
                lockedUntil = now.minusSeconds(10),
                expiresAt = now.plusSeconds(3600),
                createdAt = now.minusSeconds(60),
                updatedAt = now.minusSeconds(60),
            ),
        )

        val recovered = paymentService.createPaymentIdempotently("merchant-crash", "stuck-key", command)

        assertThat(recovered.replayed).isFalse()
        assertThat(recovered.statusCode).isEqualTo(201)
        assertThat(paymentRepository.count()).isEqualTo(1)
    }

    @Test
    fun `unexpected runtime failure releases claim so client retry with same key succeeds`() {
        val command = CreatePaymentCommand("src-1", "dst-2", 4_000L, "USD")

        assertThatThrownBy {
            paymentService.createPaymentIdempotently(
                merchantId = "merchant-retry",
                idempotencyKey = "transient-error-key",
                command = command,
                beforePersist = { throw IllegalStateException("simulated transient DB/network outage") },
            )
        }.isInstanceOf(IllegalStateException::class.java)

        assertThat(paymentRepository.count()).isZero()

        val retryResult = paymentService.createPaymentIdempotently(
            merchantId = "merchant-retry",
            idempotencyKey = "transient-error-key",
            command = command,
        )

        assertThat(retryResult.replayed).isFalse()
        assertThat(retryResult.statusCode).isEqualTo(201)
        assertThat(paymentRepository.count()).isEqualTo(1)
    }

    @Test
    fun `cleanup job removes only expired idempotency records`() {
        val now = clock.instant()
        val dummyHash = "a".repeat(64)

        idempotencyRecordRepository.saveAllAndFlush(
            listOf(
                IdempotencyRecordEntity(
                    merchantId = "m1",
                    idempotencyKey = "expired-key",
                    requestHash = dummyHash,
                    status = IdempotencyStatus.COMPLETED,
                    responseStatus = 201,
                    responseBody = "{}",
                    lockedUntil = now.minusSeconds(3600),
                    expiresAt = now.minusSeconds(1),
                    createdAt = now.minusSeconds(7200),
                ),
                IdempotencyRecordEntity(
                    merchantId = "m1",
                    idempotencyKey = "active-key",
                    requestHash = dummyHash,
                    status = IdempotencyStatus.COMPLETED,
                    responseStatus = 201,
                    responseBody = "{}",
                    lockedUntil = now,
                    expiresAt = now.plusSeconds(3600),
                    createdAt = now,
                ),
            ),
        )

        val deleted = cleanupJob.purgeExpiredKeys()

        assertThat(deleted).isEqualTo(1)
        assertThat(idempotencyRecordRepository.findAll())
            .extracting<String> { it.idempotencyKey }
            .containsExactly("active-key")
    }

    @Test
    fun `payload mismatch check works directly at service layer too`() {
        val first = CreatePaymentCommand("src-1", "dst-2", 1_000L, "USD")
        val second = first.copy(amountMinor = 2_000L)

        paymentService.createPaymentIdempotently("merchant-svc", "key-svc", first)

        assertThatThrownBy {
            paymentService.createPaymentIdempotently("merchant-svc", "key-svc", second)
        }.isInstanceOf(UnprocessableEntityException::class.java)
    }
}
