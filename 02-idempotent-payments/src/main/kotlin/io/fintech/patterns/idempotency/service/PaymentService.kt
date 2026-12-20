package io.fintech.patterns.idempotency.service

import io.fintech.patterns.common.money.Money
import io.fintech.patterns.idempotency.domain.PaymentEntity
import io.fintech.patterns.idempotency.domain.PaymentStatus
import io.fintech.patterns.idempotency.repository.PaymentRepository
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Instant
import java.util.UUID

data class CreatePaymentCommand(
    val sourceAccount: String,
    val destinationAccount: String,
    val amountMinor: Long,
    val currency: String,
)

data class PaymentResponse(
    val paymentId: UUID,
    val merchantId: String,
    val idempotencyKey: String,
    val sourceAccount: String,
    val destinationAccount: String,
    val amountMinor: Long,
    val currency: String,
    val status: PaymentStatus,
    val createdAt: Instant,
) {
    companion object {
        fun from(entity: PaymentEntity): PaymentResponse = PaymentResponse(
            paymentId = entity.id,
            merchantId = entity.merchantId,
            idempotencyKey = entity.idempotencyKey,
            sourceAccount = entity.sourceAccount,
            destinationAccount = entity.destinationAccount,
            amountMinor = entity.amountMinor,
            currency = entity.currency,
            status = entity.status,
            createdAt = entity.createdAt,
        )
    }
}

@Service
class PaymentService(
    private val idempotencyService: IdempotencyService,
    private val requestFingerprintService: RequestFingerprintService,
    private val paymentRepository: PaymentRepository,
    private val clock: Clock,
) {
    fun createPaymentIdempotently(
        merchantId: String,
        idempotencyKey: String,
        command: CreatePaymentCommand,
        httpMethod: String = "POST",
        path: String = "/api/v1/payments",
        onClaimAcquired: () -> Unit = {},
        beforePersist: () -> Unit = {},
    ): IdempotentExecutionResult {
        val money = Money.of(command.amountMinor, command.currency).requirePositive()
        val requestHash = requestFingerprintService.fingerprint(httpMethod, path, command)

        return idempotencyService.execute(
            merchantId = merchantId,
            idempotencyKey = idempotencyKey,
            requestHash = requestHash,
            successStatus = HttpStatus.CREATED,
            onClaimAcquired = onClaimAcquired,
        ) {
            beforePersist()
            val saved = paymentRepository.saveAndFlush(
                PaymentEntity(
                    merchantId = merchantId,
                    idempotencyKey = idempotencyKey,
                    sourceAccount = command.sourceAccount,
                    destinationAccount = command.destinationAccount,
                    amountMinor = money.minorUnits,
                    currency = money.currencyCode,
                    status = PaymentStatus.CAPTURED,
                    createdAt = clock.instant(),
                ),
            )
            PaymentResponse.from(saved)
        }
    }
}
