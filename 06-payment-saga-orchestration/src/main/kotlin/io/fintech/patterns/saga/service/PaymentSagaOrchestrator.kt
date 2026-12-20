package io.fintech.patterns.saga.service

import io.fintech.patterns.common.error.ResourceNotFoundException
import io.fintech.patterns.common.money.Money
import io.fintech.patterns.saga.config.SagaProperties
import io.fintech.patterns.saga.domain.PaymentSagaEntity
import io.fintech.patterns.saga.domain.SagaState
import io.fintech.patterns.saga.domain.SagaStepLogEntity
import io.fintech.patterns.saga.repository.PaymentSagaRepository
import io.fintech.patterns.saga.repository.SagaStepLogRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.util.UUID

/**
 * Durable Saga Orchestrator coordinating local wallet holds, external fraud screening,
 * and external PSP capture/refund.
 *
 * Critical production invariant:
 * - External gateway calls ([FraudCheckGateway], [PspPaymentGateway]) execute strictly
 *   OUTSIDE any database transaction so slow third-party APIs never hold DB connections or locks.
 * - Each state transition is durably persisted in its own short `REQUIRES_NEW` transaction
 *   alongside an audit record in `saga_step_logs`.
 */
@Service
class PaymentSagaOrchestrator(
    private val sagaRepository: PaymentSagaRepository,
    private val stepLogRepository: SagaStepLogRepository,
    private val walletHoldService: WalletHoldService,
    private val fraudCheckGateway: FraudCheckGateway,
    private val pspPaymentGateway: PspPaymentGateway,
    private val properties: SagaProperties,
    transactionManager: PlatformTransactionManager,
    private val clock: Clock,
) {
    private val requiresNewTx = TransactionTemplate(transactionManager).apply {
        propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRES_NEW
    }

    fun startAndExecute(
        paymentId: UUID,
        walletId: UUID,
        amount: Money,
        beforeLocalCapture: () -> Unit = {},
    ): PaymentSagaEntity {
        amount.requirePositive()
        val saga = createOrLoadSaga(paymentId, walletId, amount)
        return driveToCompletion(saga.id, beforeLocalCapture = beforeLocalCapture)
    }

    fun driveToCompletion(
        sagaId: UUID,
        maxSteps: Int = 10,
        beforeLocalCapture: () -> Unit = {},
    ): PaymentSagaEntity {
        var current = loadSaga(sagaId)
        var stepsExecuted = 0

        while (!current.state.isTerminal && stepsExecuted < maxSteps) {
            stepsExecuted += 1
            current = executeNextStep(current, beforeLocalCapture)
        }
        return current
    }

    private fun executeNextStep(
        saga: PaymentSagaEntity,
        beforeLocalCapture: () -> Unit,
    ): PaymentSagaEntity {
        val money = Money.of(saga.amountMinor, saga.currency)

        return when (saga.state) {
            SagaState.STARTED -> {
                try {
                    walletHoldService.reserveHold(saga.paymentId, saga.walletId, money)
                    transition(saga.id, "RESERVE_FUNDS", SagaState.FUNDS_RESERVED, "SUCCESS", "Reserved $money")
                } catch (ex: Exception) {
                    transition(
                        sagaId = saga.id,
                        stepName = "RESERVE_FUNDS",
                        nextState = SagaState.FAILED,
                        outcome = "FAILED",
                        details = ex.message,
                        failureReason = ex.message ?: ex.javaClass.simpleName,
                    )
                }
            }

            SagaState.FUNDS_RESERVED -> {
                // External fraud screening runs strictly outside any DB transaction
                val decision = try {
                    fraudCheckGateway.evaluate(saga.paymentId, saga.walletId, money)
                } catch (ex: Exception) {
                    FraudDecision.Declined("Fraud gateway error: ${ex.message ?: ex.javaClass.simpleName}")
                }

                when (decision) {
                    is FraudDecision.Approved ->
                        transition(saga.id, "FRAUD_CHECK", SagaState.FRAUD_APPROVED, "SUCCESS", "Fraud approved")
                    is FraudDecision.Declined ->
                        transition(
                            sagaId = saga.id,
                            stepName = "FRAUD_CHECK",
                            nextState = SagaState.COMPENSATING_RELEASE_HOLD,
                            outcome = "DECLINED",
                            details = decision.reason,
                            failureReason = decision.reason,
                        )
                }
            }

            SagaState.FRAUD_APPROVED -> {
                // External PSP capture runs strictly outside any DB transaction
                val capture = try {
                    pspPaymentGateway.capture(saga.paymentId, money)
                } catch (ex: Exception) {
                    PspCaptureResult.Declined("PSP capture error: ${ex.message ?: ex.javaClass.simpleName}")
                }

                when (capture) {
                    is PspCaptureResult.Captured ->
                        transition(
                            sagaId = saga.id,
                            stepName = "PSP_CAPTURE",
                            nextState = SagaState.PSP_CAPTURED,
                            outcome = "SUCCESS",
                            details = "Captured PSP tx ${capture.pspTransactionId}",
                            pspTransactionId = capture.pspTransactionId,
                        )
                    is PspCaptureResult.Declined ->
                        transition(
                            sagaId = saga.id,
                            stepName = "PSP_CAPTURE",
                            nextState = SagaState.COMPENSATING_RELEASE_HOLD,
                            outcome = "FAILED",
                            details = capture.reason,
                            failureReason = capture.reason,
                        )
                }
            }

            SagaState.PSP_CAPTURED -> {
                try {
                    beforeLocalCapture()
                    walletHoldService.captureHold(saga.paymentId)
                    transition(saga.id, "SETTLE_LOCAL_HOLD", SagaState.COMPLETED, "SUCCESS", "Hold captured and settled")
                } catch (ex: Exception) {
                    transition(
                        sagaId = saga.id,
                        stepName = "SETTLE_LOCAL_HOLD",
                        nextState = SagaState.COMPENSATING_REFUND_PSP,
                        outcome = "FAILED",
                        details = ex.message,
                        failureReason = ex.message ?: ex.javaClass.simpleName,
                    )
                }
            }

            SagaState.COMPENSATING_REFUND_PSP -> {
                val pspTxId = requireNotNull(saga.pspTransactionId) {
                    "Saga ${saga.id} in COMPENSATING_REFUND_PSP without pspTransactionId"
                }
                pspPaymentGateway.refund(pspTxId, money)
                transition(
                    sagaId = saga.id,
                    stepName = "COMPENSATE_REFUND_PSP",
                    nextState = SagaState.COMPENSATING_RELEASE_HOLD,
                    outcome = "COMPENSATED",
                    details = "Refunded PSP tx $pspTxId",
                )
            }

            SagaState.COMPENSATING_RELEASE_HOLD -> {
                walletHoldService.releaseHold(saga.paymentId)
                transition(
                    sagaId = saga.id,
                    stepName = "COMPENSATE_RELEASE_HOLD",
                    nextState = SagaState.FAILED,
                    outcome = "COMPENSATED",
                    details = "Released wallet hold back to available balance",
                )
            }

            SagaState.COMPLETED, SagaState.FAILED -> saga
        }
    }

    private fun createOrLoadSaga(paymentId: UUID, walletId: UUID, amount: Money): PaymentSagaEntity =
        checkNotNull(
            requiresNewTx.execute {
                sagaRepository.findByPaymentId(paymentId) ?: run {
                    val now = clock.instant()
                    sagaRepository.saveAndFlush(
                        PaymentSagaEntity(
                            paymentId = paymentId,
                            walletId = walletId,
                            amountMinor = amount.minorUnits,
                            currency = amount.currencyCode,
                            state = SagaState.STARTED,
                            nextRetryAt = now.plus(properties.recoveryLease),
                            createdAt = now,
                        ),
                    )
                }
            },
        )

    private fun loadSaga(sagaId: UUID): PaymentSagaEntity =
        sagaRepository.findById(sagaId)
            .orElseThrow { ResourceNotFoundException("Payment saga $sagaId not found") }

    private fun transition(
        sagaId: UUID,
        stepName: String,
        nextState: SagaState,
        outcome: String,
        details: String?,
        failureReason: String? = null,
        pspTransactionId: String? = null,
    ): PaymentSagaEntity =
        checkNotNull(
            requiresNewTx.execute {
                val saga = sagaRepository.findById(sagaId)
                    .orElseThrow { ResourceNotFoundException("Payment saga $sagaId not found") }
                val previous = saga.state
                val now = clock.instant()
                saga.transitionTo(
                    nextState = nextState,
                    now = now,
                    nextRetryAt = now.plus(properties.recoveryLease),
                    failureReason = failureReason,
                    pspTransactionId = pspTransactionId,
                )
                val saved = sagaRepository.saveAndFlush(saga)
                stepLogRepository.saveAndFlush(
                    SagaStepLogEntity(
                        sagaId = saved.id,
                        stepName = stepName,
                        fromState = previous,
                        toState = nextState,
                        outcome = outcome,
                        details = details?.take(500),
                        createdAt = now,
                    ),
                )
                saved
            },
        )
}
