package io.fintech.patterns.saga.service

import io.fintech.patterns.common.money.Money
import org.springframework.stereotype.Component
import java.util.UUID

sealed interface FraudDecision {
    data object Approved : FraudDecision
    data class Declined(val reason: String) : FraudDecision
}

interface FraudCheckGateway {
    fun evaluate(paymentId: UUID, walletId: UUID, amount: Money): FraudDecision
}

sealed interface PspCaptureResult {
    data class Captured(val pspTransactionId: String) : PspCaptureResult
    data class Declined(val reason: String) : PspCaptureResult
}

interface PspPaymentGateway {
    fun capture(paymentId: UUID, amount: Money): PspCaptureResult
    fun refund(pspTransactionId: String, amount: Money)
}

@Component
class DefaultFraudCheckGateway : FraudCheckGateway {
    override fun evaluate(paymentId: UUID, walletId: UUID, amount: Money): FraudDecision =
        FraudDecision.Approved
}

@Component
class DefaultPspPaymentGateway : PspPaymentGateway {
    override fun capture(paymentId: UUID, amount: Money): PspCaptureResult =
        PspCaptureResult.Captured("psp_tx_${paymentId.toString().take(8)}")

    override fun refund(pspTransactionId: String, amount: Money) {
        // Default mock PSP accepts refund idempotently
    }
}
