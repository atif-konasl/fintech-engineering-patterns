package io.fintech.patterns.locking.service

import io.fintech.patterns.common.error.InsufficientFundsException
import io.fintech.patterns.common.error.ResourceNotFoundException
import io.fintech.patterns.common.money.Money
import io.fintech.patterns.locking.repository.AccountRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.util.UUID

/**
 * ANTI-PATTERN BASELINE: Unprotected read-modify-write debit.
 *
 * Reads the current balance without acquiring a row lock and writes back the computed balance
 * without checking `@Version`. Under concurrent load, overlapping transactions overwrite each
 * other's updates ("lost updates") and can even violate balance invariants if DB CHECK constraints
 * are absent.
 */
@Service
class NaiveAccountService(
    private val accountRepository: AccountRepository,
    private val clock: Clock,
) {
    @Transactional
    fun debit(
        accountId: UUID,
        amount: Money,
        afterRead: () -> Unit = {},
    ): Long {
        amount.requirePositive()
        val account = accountRepository.findById(accountId)
            .orElseThrow { ResourceNotFoundException("Account $accountId not found") }

        afterRead()

        if (account.balanceMinor < amount.minorUnits) {
            throw InsufficientFundsException("Insufficient funds for account $accountId")
        }

        val newBalance = account.balanceMinor - amount.minorUnits
        accountRepository.updateBalanceWithoutLocking(accountId, newBalance, clock.instant())
        return newBalance
    }
}
