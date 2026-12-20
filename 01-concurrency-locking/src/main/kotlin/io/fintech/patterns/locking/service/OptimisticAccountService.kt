package io.fintech.patterns.locking.service

import io.fintech.patterns.common.error.ConflictException
import io.fintech.patterns.common.error.PreconditionFailedException
import io.fintech.patterns.common.error.ResourceNotFoundException
import io.fintech.patterns.common.money.Money
import io.fintech.patterns.locking.domain.AccountEntity
import io.fintech.patterns.locking.domain.AccountTransferEntity
import io.fintech.patterns.locking.repository.AccountRepository
import io.fintech.patterns.locking.repository.AccountTransferRepository
import org.springframework.orm.ObjectOptimisticLockingFailureException
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.time.Duration
import java.util.UUID
import java.util.concurrent.ThreadLocalRandom

data class OptimisticResult<T>(
    val value: T,
    val attempts: Int,
)

/**
 * Optimistic locking service backed by Hibernate `@Version` with retries executed strictly
 * OUTSIDE the transaction boundary.
 *
 * Critical Spring/Hibernate rule: catching [ObjectOptimisticLockingFailureException] inside an
 * active `@Transactional` method reuses a stale Hibernate persistence context and an aborted
 * PostgreSQL transaction. Using [TransactionTemplate] with `PROPAGATION_REQUIRES_NEW` ensures
 * every attempt gets a fresh session and transaction.
 */
@Service
class OptimisticAccountService(
    private val accountRepository: AccountRepository,
    private val transferRepository: AccountTransferRepository,
    transactionManager: PlatformTransactionManager,
    private val clock: Clock,
) {
    private val requiresNewTx = TransactionTemplate(transactionManager).apply {
        propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRES_NEW
    }

    fun debit(
        accountId: UUID,
        amount: Money,
        maxAttempts: Int = DEFAULT_MAX_ATTEMPTS,
        initialBackoff: Duration = DEFAULT_INITIAL_BACKOFF,
    ): OptimisticResult<AccountEntity> = executeWithOptimisticRetry(maxAttempts, initialBackoff) {
        val account = accountRepository.findById(accountId)
            .orElseThrow { ResourceNotFoundException("Account $accountId not found") }
        account.debit(amount, clock.instant())
        accountRepository.saveAndFlush(account)
    }

    fun transfer(
        fromAccountId: UUID,
        toAccountId: UUID,
        amount: Money,
        maxAttempts: Int = DEFAULT_MAX_ATTEMPTS,
        initialBackoff: Duration = DEFAULT_INITIAL_BACKOFF,
    ): OptimisticResult<AccountTransferEntity> {
        require(fromAccountId != toAccountId) { "Cannot transfer to the same account" }
        amount.requirePositive()

        return executeWithOptimisticRetry(maxAttempts, initialBackoff) {
            val accounts = accountRepository.findAllById(listOf(fromAccountId, toAccountId))
                .associateBy { it.id }

            val from = accounts[fromAccountId]
                ?: throw ResourceNotFoundException("Source account $fromAccountId not found")
            val to = accounts[toAccountId]
                ?: throw ResourceNotFoundException("Destination account $toAccountId not found")

            val now = clock.instant()
            from.debit(amount, now)
            to.credit(amount, now)

            accountRepository.saveAllAndFlush(listOf(from, to))
            transferRepository.save(
                AccountTransferEntity(
                    fromAccountId = fromAccountId,
                    toAccountId = toAccountId,
                    amountMinor = amount.minorUnits,
                    currency = amount.currencyCode,
                    strategy = "OPTIMISTIC_RETRY",
                    createdAt = now,
                ),
            )
        }
    }

    /**
     * Enforces HTTP `If-Match` optimistic concurrency across stateless API calls.
     * Does NOT retry automatically because the client must inspect the fresh resource state.
     */
    fun updateDailyLimitWithExpectedVersion(
        accountId: UUID,
        expectedVersion: Long,
        newDailyLimitMinor: Long,
    ): AccountEntity =
        try {
            checkNotNull(
                requiresNewTx.execute {
                    val account = accountRepository.findById(accountId)
                        .orElseThrow { ResourceNotFoundException("Account $accountId not found") }
                    if (account.version != expectedVersion) {
                        throw PreconditionFailedException(
                            "ETag mismatch for account $accountId: expected version $expectedVersion, current is ${account.version}",
                        )
                    }
                    account.updateDailyLimit(newDailyLimitMinor, clock.instant())
                    accountRepository.saveAndFlush(account)
                },
            )
        } catch (ex: ObjectOptimisticLockingFailureException) {
            throw PreconditionFailedException(
                "Account $accountId was modified concurrently while applying update for version $expectedVersion",
            )
        }

    private fun <T> executeWithOptimisticRetry(
        maxAttempts: Int,
        initialBackoff: Duration,
        attemptAction: () -> T,
    ): OptimisticResult<T> {
        require(maxAttempts > 0) { "maxAttempts must be > 0" }
        var lastFailure: ObjectOptimisticLockingFailureException? = null

        for (attempt in 1..maxAttempts) {
            try {
                val result = checkNotNull(requiresNewTx.execute { attemptAction() })
                return OptimisticResult(value = result, attempts = attempt)
            } catch (ex: ObjectOptimisticLockingFailureException) {
                lastFailure = ex
                if (attempt < maxAttempts) {
                    backoffWithJitter(initialBackoff, attempt)
                }
            }
        }

        throw ConflictException(
            message = "Exhausted $maxAttempts optimistic locking attempts due to concurrent modifications",
            errorCode = "OPTIMISTIC_LOCK_RETRIES_EXHAUSTED",
            cause = lastFailure,
        )
    }

    private fun backoffWithJitter(initialBackoff: Duration, attempt: Int) {
        val baseMs = initialBackoff.toMillis().coerceAtLeast(1L)
        val exponentialMs = (baseMs * (1L shl (attempt - 1).coerceAtMost(6))).coerceAtMost(MAX_BACKOFF_MS)
        val jitterMs = ThreadLocalRandom.current().nextLong(0L, exponentialMs + 1L)
        Thread.sleep(jitterMs)
    }

    companion object {
        const val DEFAULT_MAX_ATTEMPTS = 25
        val DEFAULT_INITIAL_BACKOFF: Duration = Duration.ofMillis(5)
        private const val MAX_BACKOFF_MS = 200L
    }
}
