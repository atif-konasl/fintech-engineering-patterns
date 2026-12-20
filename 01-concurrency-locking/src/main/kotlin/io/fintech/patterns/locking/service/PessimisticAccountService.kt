package io.fintech.patterns.locking.service

import io.fintech.patterns.common.error.ResourceNotFoundException
import io.fintech.patterns.common.money.Money
import io.fintech.patterns.locking.domain.AccountEntity
import io.fintech.patterns.locking.domain.AccountTransferEntity
import io.fintech.patterns.locking.repository.AccountRepository
import io.fintech.patterns.locking.repository.AccountTransferRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Duration
import java.util.UUID

/**
 * Pessimistic locking service using PostgreSQL row-level `SELECT ... FOR UPDATE`.
 *
 * Best suited for hot accounts (e.g., merchant settlement or treasury pools) where high
 * contention would otherwise trigger excessive optimistic lock retry storms.
 */
@Service
class PessimisticAccountService(
    private val accountRepository: AccountRepository,
    private val transferRepository: AccountTransferRepository,
    private val postgresLockTimeout: PostgresLockTimeout,
    private val clock: Clock,
) {
    @Transactional
    fun debit(
        accountId: UUID,
        amount: Money,
        lockTimeout: Duration = DEFAULT_LOCK_TIMEOUT,
    ): AccountEntity = postgresLockTimeout.translateLockTimeout {
        postgresLockTimeout.apply(lockTimeout)
        val account = accountRepository.findByIdForUpdate(accountId)
            ?: throw ResourceNotFoundException("Account $accountId not found")

        account.debit(amount, clock.instant())
        accountRepository.saveAndFlush(account)
    }

    /**
     * Transfers [amount] from [fromAccountId] to [toAccountId] while acquiring both row locks
     * in deterministic primary-key order (`ORDER BY id ASC`), preventing circular-wait deadlocks.
     */
    @Transactional
    fun transferOrdered(
        fromAccountId: UUID,
        toAccountId: UUID,
        amount: Money,
        lockTimeout: Duration = DEFAULT_LOCK_TIMEOUT,
    ): AccountTransferEntity {
        require(fromAccountId != toAccountId) { "Cannot transfer to the same account" }
        amount.requirePositive()

        return postgresLockTimeout.translateLockTimeout {
            postgresLockTimeout.apply(lockTimeout)

            val lockedAccounts = accountRepository
                .findAllByIdInForUpdateOrdered(listOf(fromAccountId, toAccountId))
                .associateBy { it.id }

            val from = lockedAccounts[fromAccountId]
                ?: throw ResourceNotFoundException("Source account $fromAccountId not found")
            val to = lockedAccounts[toAccountId]
                ?: throw ResourceNotFoundException("Destination account $toAccountId not found")

            val now = clock.instant()
            from.debit(amount, now)
            to.credit(amount, now)

            accountRepository.saveAll(listOf(from, to))
            transferRepository.save(
                AccountTransferEntity(
                    fromAccountId = fromAccountId,
                    toAccountId = toAccountId,
                    amountMinor = amount.minorUnits,
                    currency = amount.currencyCode,
                    strategy = "PESSIMISTIC_ORDERED",
                    createdAt = now,
                ),
            )
        }
    }

    /**
     * Intentionally locks accounts in caller order (not sorted by ID) to demonstrate how
     * bidirectional A->B and B->A transfers cause PostgreSQL deadlock (`40P01`).
     */
    @Transactional
    fun transferUnorderedForDeadlockDemo(
        fromAccountId: UUID,
        toAccountId: UUID,
        amount: Money,
        afterFirstLock: () -> Unit = {},
    ) {
        val from = accountRepository.findByIdForUpdate(fromAccountId)
            ?: throw ResourceNotFoundException("Source account $fromAccountId not found")
        afterFirstLock()
        val to = accountRepository.findByIdForUpdate(toAccountId)
            ?: throw ResourceNotFoundException("Destination account $toAccountId not found")

        val now = clock.instant()
        from.debit(amount, now)
        to.credit(amount, now)
        accountRepository.saveAll(listOf(from, to))
    }

    companion object {
        val DEFAULT_LOCK_TIMEOUT: Duration = Duration.ofSeconds(2)
    }
}
