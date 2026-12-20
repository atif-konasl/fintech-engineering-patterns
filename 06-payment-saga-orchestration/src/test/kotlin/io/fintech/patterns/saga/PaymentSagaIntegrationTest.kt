package io.fintech.patterns.saga

import io.fintech.patterns.common.money.Money
import io.fintech.patterns.common.test.PostgresTestContainerConfig
import io.fintech.patterns.saga.domain.PaymentSagaEntity
import io.fintech.patterns.saga.domain.SagaState
import io.fintech.patterns.saga.domain.WalletHoldStatus
import io.fintech.patterns.saga.repository.PaymentSagaRepository
import io.fintech.patterns.saga.repository.SagaStepLogRepository
import io.fintech.patterns.saga.repository.SagaWalletRepository
import io.fintech.patterns.saga.repository.WalletHoldRepository
import io.fintech.patterns.saga.service.FraudCheckGateway
import io.fintech.patterns.saga.service.FraudDecision
import io.fintech.patterns.saga.service.PaymentSagaOrchestrator
import io.fintech.patterns.saga.service.PspCaptureResult
import io.fintech.patterns.saga.service.PspPaymentGateway
import io.fintech.patterns.saga.service.SagaRecoveryWorker
import io.fintech.patterns.saga.service.WalletHoldService
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.test.context.TestPropertySource
import java.time.Clock
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

@SpringBootTest
@Import(
    PostgresTestContainerConfig::class,
    PaymentSagaIntegrationTest.StubGatewayConfig::class,
)
@TestPropertySource(properties = ["saga.recovery-enabled=false"])
class PaymentSagaIntegrationTest {

    @TestConfiguration(proxyBeanMethods = false)
    class StubGatewayConfig {
        @Bean
        @Primary
        fun stubFraudGateway(): ConfigurableFraudGateway = ConfigurableFraudGateway()

        @Bean
        @Primary
        fun stubPspGateway(): ConfigurablePspGateway = ConfigurablePspGateway()
    }

    class ConfigurableFraudGateway : FraudCheckGateway {
        @Volatile
        var nextDecision: FraudDecision = FraudDecision.Approved

        override fun evaluate(paymentId: UUID, walletId: UUID, amount: Money): FraudDecision = nextDecision

        fun reset() {
            nextDecision = FraudDecision.Approved
        }
    }

    class ConfigurablePspGateway : PspPaymentGateway {
        @Volatile
        var failCaptureReason: String? = null
        val refundedTransactions: MutableList<String> = CopyOnWriteArrayList()

        override fun capture(paymentId: UUID, amount: Money): PspCaptureResult =
            failCaptureReason?.let { PspCaptureResult.Declined(it) }
                ?: PspCaptureResult.Captured("psp_tx_${paymentId.toString().take(8)}")

        override fun refund(pspTransactionId: String, amount: Money) {
            refundedTransactions.add(pspTransactionId)
        }

        fun reset() {
            failCaptureReason = null
            refundedTransactions.clear()
        }
    }

    @Autowired
    private lateinit var orchestrator: PaymentSagaOrchestrator

    @Autowired
    private lateinit var recoveryWorker: SagaRecoveryWorker

    @Autowired
    private lateinit var walletHoldService: WalletHoldService

    @Autowired
    private lateinit var fraudGateway: ConfigurableFraudGateway

    @Autowired
    private lateinit var pspGateway: ConfigurablePspGateway

    @Autowired
    private lateinit var walletRepository: SagaWalletRepository

    @Autowired
    private lateinit var holdRepository: WalletHoldRepository

    @Autowired
    private lateinit var sagaRepository: PaymentSagaRepository

    @Autowired
    private lateinit var stepLogRepository: SagaStepLogRepository

    @Autowired
    private lateinit var clock: Clock

    @BeforeEach
    fun resetState() {
        fraudGateway.reset()
        pspGateway.reset()
        stepLogRepository.deleteAllInBatch()
        sagaRepository.deleteAllInBatch()
        holdRepository.deleteAllInBatch()
        walletRepository.deleteAllInBatch()
    }

    @Test
    fun `happy path completes saga, captures hold, and logs every transition`() {
        val wallet = walletHoldService.createWallet("user-1", Money.of(50_000L, "EUR"))
        val paymentId = UUID.randomUUID()

        val result = orchestrator.startAndExecute(paymentId, wallet.id, Money.of(15_000L, "EUR"))

        val updatedWallet = walletRepository.findById(wallet.id).orElseThrow()
        val hold = holdRepository.findByPaymentId(paymentId)
        val logs = stepLogRepository.findAllBySagaIdOrderByCreatedAtAsc(result.id)

        assertThat(result.state).isEqualTo(SagaState.COMPLETED)
        assertThat(result.pspTransactionId).isNotBlank()
        assertThat(updatedWallet.availableMinor).isEqualTo(35_000L)
        assertThat(updatedWallet.heldMinor).isZero()
        assertThat(hold?.status).isEqualTo(WalletHoldStatus.CAPTURED)
        assertThat(logs.map { it.stepName }).containsExactly(
            "RESERVE_FUNDS",
            "FRAUD_CHECK",
            "PSP_CAPTURE",
            "SETTLE_LOCAL_HOLD",
        )
    }

    @Test
    fun `fraud rejection compensates by releasing wallet hold cleanly`() {
        val wallet = walletHoldService.createWallet("user-fraud", Money.of(20_000L, "USD"))
        fraudGateway.nextDecision = FraudDecision.Declined("High velocity risk score")
        val paymentId = UUID.randomUUID()

        val result = orchestrator.startAndExecute(paymentId, wallet.id, Money.of(12_000L, "USD"))

        val updatedWallet = walletRepository.findById(wallet.id).orElseThrow()
        val hold = holdRepository.findByPaymentId(paymentId)

        assertThat(result.state).isEqualTo(SagaState.FAILED)
        assertThat(result.failureReason).contains("High velocity risk score")
        assertThat(updatedWallet.availableMinor).isEqualTo(20_000L)
        assertThat(updatedWallet.heldMinor).isZero()
        assertThat(hold?.status).isEqualTo(WalletHoldStatus.RELEASED)
    }

    @Test
    fun `PSP capture failure after fraud approval releases wallet hold cleanly`() {
        val wallet = walletHoldService.createWallet("user-psp-fail", Money.of(30_000L, "EUR"))
        pspGateway.failCaptureReason = "Issuer do-not-honor"
        val paymentId = UUID.randomUUID()

        val result = orchestrator.startAndExecute(paymentId, wallet.id, Money.of(10_000L, "EUR"))

        val updatedWallet = walletRepository.findById(wallet.id).orElseThrow()
        assertThat(result.state).isEqualTo(SagaState.FAILED)
        assertThat(updatedWallet.availableMinor).isEqualTo(30_000L)
        assertThat(updatedWallet.heldMinor).isZero()
    }

    @Test
    fun `post-capture failure triggers full compensation chain - REFUND_PSP then RELEASE_HOLD`() {
        val wallet = walletHoldService.createWallet("user-post-capture", Money.of(40_000L, "EUR"))
        val paymentId = UUID.randomUUID()

        val result = orchestrator.startAndExecute(
            paymentId = paymentId,
            walletId = wallet.id,
            amount = Money.of(10_000L, "EUR"),
            beforeLocalCapture = { throw IllegalStateException("Local settlement ledger outage") },
        )

        val updatedWallet = walletRepository.findById(wallet.id).orElseThrow()
        val logs = stepLogRepository.findAllBySagaIdOrderByCreatedAtAsc(result.id)

        assertThat(result.state).isEqualTo(SagaState.FAILED)
        assertThat(pspGateway.refundedTransactions).containsExactly(result.pspTransactionId)
        assertThat(updatedWallet.availableMinor).isEqualTo(40_000L)
        assertThat(updatedWallet.heldMinor).isZero()
        assertThat(logs.map { it.stepName }).containsExactly(
            "RESERVE_FUNDS",
            "FRAUD_CHECK",
            "PSP_CAPTURE",
            "SETTLE_LOCAL_HOLD",
            "COMPENSATE_REFUND_PSP",
            "COMPENSATE_RELEASE_HOLD",
        )
    }

    @Test
    fun `recovery worker picks up crashed mid-flight saga and drives it to COMPLETED`() {
        val wallet = walletHoldService.createWallet("user-crash", Money.of(25_000L, "GBP"))
        val paymentId = UUID.randomUUID()
        val amount = Money.of(5_000L, "GBP")

        // Simulate a worker that reserved funds, persisted FUNDS_RESERVED, and crashed before Fraud check
        walletHoldService.reserveHold(paymentId, wallet.id, amount)
        val past = clock.instant().minusSeconds(60)
        val crashedSaga = sagaRepository.saveAndFlush(
            PaymentSagaEntity(
                paymentId = paymentId,
                walletId = wallet.id,
                amountMinor = amount.minorUnits,
                currency = amount.currencyCode,
                state = SagaState.FUNDS_RESERVED,
                nextRetryAt = past,
                createdAt = past,
                updatedAt = past,
            ),
        )

        val recoveredIds = recoveryWorker.recoverStuckSagas(now = clock.instant())

        val finalSaga = sagaRepository.findById(crashedSaga.id).orElseThrow()
        val finalWallet = walletRepository.findById(wallet.id).orElseThrow()

        assertThat(recoveredIds).containsExactly(crashedSaga.id)
        assertThat(finalSaga.state).isEqualTo(SagaState.COMPLETED)
        assertThat(finalSaga.retryCount).isEqualTo(1)
        assertThat(finalWallet.availableMinor).isEqualTo(20_000L)
        assertThat(finalWallet.heldMinor).isZero()
    }

    @Test
    fun `wallet hold reserve and release are strictly idempotent across duplicate calls`() {
        val wallet = walletHoldService.createWallet("user-idem", Money.of(10_000L, "USD"))
        val paymentId = UUID.randomUUID()
        val amount = Money.of(4_000L, "USD")

        walletHoldService.reserveHold(paymentId, wallet.id, amount)
        walletHoldService.reserveHold(paymentId, wallet.id, amount) // Duplicate call

        val afterReserve = walletRepository.findById(wallet.id).orElseThrow()
        assertThat(afterReserve.availableMinor).isEqualTo(6_000L)
        assertThat(afterReserve.heldMinor).isEqualTo(4_000L)

        walletHoldService.releaseHold(paymentId)
        walletHoldService.releaseHold(paymentId) // Duplicate compensation

        val afterRelease = walletRepository.findById(wallet.id).orElseThrow()
        assertThat(afterRelease.availableMinor).isEqualTo(10_000L)
        assertThat(afterRelease.heldMinor).isZero()
    }
}
