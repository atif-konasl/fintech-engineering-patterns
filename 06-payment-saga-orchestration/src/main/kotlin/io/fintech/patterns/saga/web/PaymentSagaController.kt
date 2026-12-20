package io.fintech.patterns.saga.web

import io.fintech.patterns.common.error.ResourceNotFoundException
import io.fintech.patterns.common.money.Money
import io.fintech.patterns.saga.domain.PaymentSagaEntity
import io.fintech.patterns.saga.domain.SagaState
import io.fintech.patterns.saga.repository.PaymentSagaRepository
import io.fintech.patterns.saga.service.PaymentSagaOrchestrator
import io.fintech.patterns.saga.service.WalletHoldService
import jakarta.validation.Valid
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.time.Instant
import java.util.UUID

data class CreateWalletRequest(
    @field:NotBlank
    val ownerId: String,
    @field:Min(0)
    val initialBalanceMinor: Long,
    @field:Size(min = 3, max = 3)
    val currency: String,
)

data class WalletResponse(
    val walletId: UUID,
    val ownerId: String,
    val availableMinor: Long,
    val heldMinor: Long,
    val currency: String,
)

data class StartPaymentSagaRequest(
    val paymentId: UUID = UUID.randomUUID(),
    val walletId: UUID,
    @field:Min(1)
    val amountMinor: Long,
    @field:Size(min = 3, max = 3)
    val currency: String,
)

data class PaymentSagaResponse(
    val sagaId: UUID,
    val paymentId: UUID,
    val walletId: UUID,
    val amountMinor: Long,
    val currency: String,
    val state: SagaState,
    val pspTransactionId: String?,
    val failureReason: String?,
    val updatedAt: Instant,
) {
    companion object {
        fun from(entity: PaymentSagaEntity): PaymentSagaResponse = PaymentSagaResponse(
            sagaId = entity.id,
            paymentId = entity.paymentId,
            walletId = entity.walletId,
            amountMinor = entity.amountMinor,
            currency = entity.currency,
            state = entity.state,
            pspTransactionId = entity.pspTransactionId,
            failureReason = entity.failureReason,
            updatedAt = entity.updatedAt,
        )
    }
}

@RestController
@RequestMapping("/api/v1/sagas")
class PaymentSagaController(
    private val walletHoldService: WalletHoldService,
    private val orchestrator: PaymentSagaOrchestrator,
    private val sagaRepository: PaymentSagaRepository,
) {
    @PostMapping("/wallets")
    fun createWallet(@Valid @RequestBody request: CreateWalletRequest): ResponseEntity<WalletResponse> {
        val wallet = walletHoldService.createWallet(
            ownerId = request.ownerId,
            initialAvailable = Money.of(request.initialBalanceMinor, request.currency),
        )
        return ResponseEntity.status(HttpStatus.CREATED).body(
            WalletResponse(
                walletId = wallet.id,
                ownerId = wallet.ownerId,
                availableMinor = wallet.availableMinor,
                heldMinor = wallet.heldMinor,
                currency = wallet.currency,
            ),
        )
    }

    @PostMapping("/payments")
    fun executePaymentSaga(@Valid @RequestBody request: StartPaymentSagaRequest): ResponseEntity<PaymentSagaResponse> {
        val result = orchestrator.startAndExecute(
            paymentId = request.paymentId,
            walletId = request.walletId,
            amount = Money.of(request.amountMinor, request.currency),
        )
        val status = if (result.state == SagaState.COMPLETED) HttpStatus.CREATED else HttpStatus.UNPROCESSABLE_ENTITY
        return ResponseEntity.status(status).body(PaymentSagaResponse.from(result))
    }

    @GetMapping("/payments/{sagaId}")
    fun getSaga(@PathVariable sagaId: UUID): PaymentSagaResponse {
        val saga = sagaRepository.findById(sagaId)
            .orElseThrow { ResourceNotFoundException("Payment saga $sagaId not found") }
        return PaymentSagaResponse.from(saga)
    }
}
