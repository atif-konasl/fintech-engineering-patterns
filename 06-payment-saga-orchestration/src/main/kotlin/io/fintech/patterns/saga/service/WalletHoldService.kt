package io.fintech.patterns.saga.service

import io.fintech.patterns.common.error.ResourceNotFoundException
import io.fintech.patterns.common.money.CurrencyMismatchException
import io.fintech.patterns.common.money.Money
import io.fintech.patterns.saga.domain.SagaWalletEntity
import io.fintech.patterns.saga.domain.WalletHoldEntity
import io.fintech.patterns.saga.domain.WalletHoldStatus
import io.fintech.patterns.saga.repository.SagaWalletRepository
import io.fintech.patterns.saga.repository.WalletHoldRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.util.UUID

/**
 * Idempotent local wallet hold manager.
 *
 * Because every hold is uniquely keyed by `payment_id`, re-running [reserveHold], [captureHold],
 * or [releaseHold] during Saga crash recovery is safe and can never double-debit or double-refund.
 */
@Service
class WalletHoldService(
    private val walletRepository: SagaWalletRepository,
    private val holdRepository: WalletHoldRepository,
    private val clock: Clock,
) {
    @Transactional
    fun createWallet(ownerId: String, initialAvailable: Money): SagaWalletEntity {
        initialAvailable.requireNonNegative()
        return walletRepository.saveAndFlush(
            SagaWalletEntity(
                ownerId = ownerId,
                availableMinor = initialAvailable.minorUnits,
                currency = initialAvailable.currencyCode,
                createdAt = clock.instant(),
            ),
        )
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun reserveHold(paymentId: UUID, walletId: UUID, amount: Money): WalletHoldEntity {
        amount.requirePositive()
        val existing = holdRepository.findByPaymentIdForUpdate(paymentId)
        if (existing != null) {
            return existing // Idempotent retry
        }

        val wallet = walletRepository.findByIdForUpdate(walletId)
            ?: throw ResourceNotFoundException("Wallet $walletId not found")
        if (wallet.currency != amount.currencyCode) {
            throw CurrencyMismatchException(wallet.currency, amount.currencyCode)
        }

        val now = clock.instant()
        wallet.reserve(amount.minorUnits, now)
        walletRepository.save(wallet)

        return holdRepository.saveAndFlush(
            WalletHoldEntity(
                paymentId = paymentId,
                walletId = walletId,
                amountMinor = amount.minorUnits,
                currency = amount.currencyCode,
                status = WalletHoldStatus.HELD,
                createdAt = now,
            ),
        )
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun captureHold(paymentId: UUID) {
        val hold = holdRepository.findByPaymentIdForUpdate(paymentId)
            ?: throw ResourceNotFoundException("Wallet hold for payment $paymentId not found")
        if (hold.status == WalletHoldStatus.CAPTURED) {
            return // Idempotent retry
        }
        check(hold.status == WalletHoldStatus.HELD) {
            "Cannot capture hold for payment $paymentId in status ${hold.status}"
        }

        val wallet = walletRepository.findByIdForUpdate(hold.walletId)
            ?: throw ResourceNotFoundException("Wallet ${hold.walletId} not found")
        val now = clock.instant()
        wallet.captureHold(hold.amountMinor, now)
        hold.status = WalletHoldStatus.CAPTURED
        hold.updatedAt = now
        walletRepository.save(wallet)
        holdRepository.saveAndFlush(hold)
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun releaseHold(paymentId: UUID) {
        val hold = holdRepository.findByPaymentIdForUpdate(paymentId) ?: return // Nothing was ever held
        if (hold.status == WalletHoldStatus.RELEASED) {
            return // Idempotent compensation retry
        }
        check(hold.status == WalletHoldStatus.HELD) {
            "Cannot release hold for payment $paymentId in status ${hold.status}"
        }

        val wallet = walletRepository.findByIdForUpdate(hold.walletId)
            ?: throw ResourceNotFoundException("Wallet ${hold.walletId} not found")
        val now = clock.instant()
        wallet.releaseHold(hold.amountMinor, now)
        hold.status = WalletHoldStatus.RELEASED
        hold.updatedAt = now
        walletRepository.save(wallet)
        holdRepository.saveAndFlush(hold)
    }
}
