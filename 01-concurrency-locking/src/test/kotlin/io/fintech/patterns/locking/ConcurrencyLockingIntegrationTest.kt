package io.fintech.patterns.locking

import io.fintech.patterns.common.error.InsufficientFundsException
import io.fintech.patterns.common.error.LockAcquisitionTimeoutException
import io.fintech.patterns.common.money.Money
import io.fintech.patterns.common.test.ConcurrencyHarness
import io.fintech.patterns.common.test.PostgresTestContainerConfig
import io.fintech.patterns.locking.domain.AccountEntity
import io.fintech.patterns.locking.domain.PayoutJobEntity
import io.fintech.patterns.locking.domain.PayoutJobStatus
import io.fintech.patterns.locking.repository.AccountRepository
import io.fintech.patterns.locking.repository.AccountTransferRepository
import io.fintech.patterns.locking.repository.PayoutJobRepository
import io.fintech.patterns.locking.service.NaiveAccountService
import io.fintech.patterns.locking.service.OptimisticAccountService
import io.fintech.patterns.locking.service.PayoutJobWorker
import io.fintech.patterns.locking.service.PessimisticAccountService
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.dao.CannotAcquireLockException
import org.springframework.dao.PessimisticLockingFailureException
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.sql.SQLException
import java.time.Clock
import java.time.Duration
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@SpringBootTest
@Import(PostgresTestContainerConfig::class)
class ConcurrencyLockingIntegrationTest {

    private val logger = LoggerFactory.getLogger(javaClass)

    @Autowired
    private lateinit var accountRepository: AccountRepository

    @Autowired
    private lateinit var transferRepository: AccountTransferRepository

    @Autowired
    private lateinit var payoutJobRepository: PayoutJobRepository

    @Autowired
    private lateinit var naiveAccountService: NaiveAccountService

    @Autowired
    private lateinit var pessimisticAccountService: PessimisticAccountService

    @Autowired
    private lateinit var optimisticAccountService: OptimisticAccountService

    @Autowired
    private lateinit var payoutJobWorker: PayoutJobWorker

    @Autowired
    private lateinit var transactionManager: PlatformTransactionManager

    @Autowired
    private lateinit var clock: Clock

    @BeforeEach
    fun cleanUp() {
        transferRepository.deleteAllInBatch()
        payoutJobRepository.deleteAllInBatch()
        accountRepository.deleteAllInBatch()
    }

    @Test
    fun `naive read-modify-write loses updates when concurrent transactions overlap`() {
        val account = createAccount(balanceMinor = 100_000L)
        val threads = 10
        val overlapBarrier = CyclicBarrier(threads)

        val result = ConcurrencyHarness.runConcurrently(threads) {
            naiveAccountService.debit(
                accountId = account.id,
                amount = Money.of(1_000L, "USD"),
                afterRead = { overlapBarrier.await(5, TimeUnit.SECONDS) },
            )
        }

        val reloaded = accountRepository.findById(account.id).orElseThrow()
        assertThat(result.successCount).isEqualTo(threads)
        // Expected balance if serialized would be 90_000; because all 10 read 100_000 concurrently,
        // 9 updates are silently lost and balance ends at 99_000.
        assertThat(reloaded.balanceMinor).isGreaterThan(90_000L)
        assertThat(reloaded.balanceMinor).isEqualTo(99_000L)
    }

    @Test
    fun `pessimistic locking prevents lost updates across 50 concurrent debits`() {
        val account = createAccount(balanceMinor = 100_000L)
        val threads = 50

        val result = ConcurrencyHarness.runConcurrently(threads) {
            pessimisticAccountService.debit(
                accountId = account.id,
                amount = Money.of(1_000L, "USD"),
                lockTimeout = Duration.ofSeconds(10),
            )
        }

        val reloaded = accountRepository.findById(account.id).orElseThrow()
        assertThat(result.successCount).isEqualTo(threads)
        assertThat(result.failureCount).isZero()
        assertThat(reloaded.balanceMinor).isEqualTo(50_000L)
        assertThat(reloaded.version).isEqualTo(threads.toLong())
    }

    @Test
    fun `pessimistic locking prevents double spend when balance covers only one debit`() {
        val account = createAccount(balanceMinor = 10_000L)
        val threads = 30

        val result = ConcurrencyHarness.runConcurrently(threads) {
            pessimisticAccountService.debit(
                accountId = account.id,
                amount = Money.of(10_000L, "USD"),
                lockTimeout = Duration.ofSeconds(10),
            )
        }

        val reloaded = accountRepository.findById(account.id).orElseThrow()
        assertThat(result.successCount).isEqualTo(1)
        assertThat(result.failuresOf<InsufficientFundsException>()).hasSize(threads - 1)
        assertThat(reloaded.balanceMinor).isZero()
    }

    @Test
    fun `optimistic locking with fresh-transaction retry prevents lost updates`() {
        val account = createAccount(balanceMinor = 100_000L)
        val threads = 25

        val result = ConcurrencyHarness.runConcurrently(threads) {
            optimisticAccountService.debit(
                accountId = account.id,
                amount = Money.of(1_000L, "USD"),
                maxAttempts = 40,
            )
        }

        val reloaded = accountRepository.findById(account.id).orElseThrow()
        val totalAttempts = result.successes().sumOf { it.attempts }

        assertThat(result.successCount).isEqualTo(threads)
        assertThat(reloaded.balanceMinor).isEqualTo(75_000L)
        assertThat(totalAttempts).isGreaterThan(threads)
    }

    @Test
    fun `ordered pessimistic transfers prevent deadlocks under bidirectional contention`() {
        val accountA = createAccount(balanceMinor = 500_000L)
        val accountB = createAccount(balanceMinor = 500_000L)
        val threads = 40 // 20 A->B and 20 B->A simultaneously

        val result = ConcurrencyHarness.runConcurrently(threads) { idx ->
            val from = if (idx % 2 == 0) accountA.id else accountB.id
            val to = if (idx % 2 == 0) accountB.id else accountA.id
            pessimisticAccountService.transferOrdered(
                fromAccountId = from,
                toAccountId = to,
                amount = Money.of(1_000L, "USD"),
                lockTimeout = Duration.ofSeconds(10),
            )
        }

        val reloadedA = accountRepository.findById(accountA.id).orElseThrow()
        val reloadedB = accountRepository.findById(accountB.id).orElseThrow()

        assertThat(result.successCount).isEqualTo(threads)
        assertThat(result.failureCount).isZero()
        assertThat(reloadedA.balanceMinor).isEqualTo(500_000L)
        assertThat(reloadedB.balanceMinor).isEqualTo(500_000L)
        assertThat(reloadedA.balanceMinor + reloadedB.balanceMinor).isEqualTo(1_000_000L)
    }

    @Test
    fun `unordered pessimistic transfers reproduce PostgreSQL 40P01 deadlock`() {
        val accountA = createAccount(balanceMinor = 100_000L)
        val accountB = createAccount(balanceMinor = 100_000L)
        val firstLockBarrier = CyclicBarrier(2)

        val result = ConcurrencyHarness.runConcurrently(threads = 2) { idx ->
            val from = if (idx == 0) accountA.id else accountB.id
            val to = if (idx == 0) accountB.id else accountA.id
            pessimisticAccountService.transferUnorderedForDeadlockDemo(
                fromAccountId = from,
                toAccountId = to,
                amount = Money.of(1_000L, "USD"),
                afterFirstLock = { firstLockBarrier.await(5, TimeUnit.SECONDS) },
            )
        }

        // PostgreSQL detects the circular wait, aborts one transaction with SQLSTATE 40P01, and lets the other commit
        assertThat(result.successCount).isEqualTo(1)
        assertThat(result.failureCount).isEqualTo(1)
        val failure = result.failures().single()
        assertThat(failure).isInstanceOfAny(
            CannotAcquireLockException::class.java,
            PessimisticLockingFailureException::class.java,
        )
        assertThat(hasPostgresSqlState(failure, "40P01")).isTrue()
    }

    @Test
    fun `pessimistic lock timeout fails fast when another transaction holds the row lock`() {
        val account = createAccount(balanceMinor = 50_000L)
        val lockAcquired = CountDownLatch(1)
        val releaseLock = CountDownLatch(1)
        val txTemplate = TransactionTemplate(transactionManager)
        val executor = Executors.newSingleThreadExecutor()

        try {
            val holderFuture = executor.submit {
                txTemplate.executeWithoutResult {
                    accountRepository.findByIdForUpdate(account.id)
                    lockAcquired.countDown()
                    releaseLock.await(5, TimeUnit.SECONDS)
                }
            }

            assertThat(lockAcquired.await(5, TimeUnit.SECONDS)).isTrue()

            val startNanos = System.nanoTime()
            val outcome = runCatching {
                pessimisticAccountService.debit(
                    accountId = account.id,
                    amount = Money.of(1_000L, "USD"),
                    lockTimeout = Duration.ofMillis(200),
                )
            }
            val elapsedMs = Duration.ofNanos(System.nanoTime() - startNanos).toMillis()

            assertThat(outcome.exceptionOrNull()).isInstanceOf(LockAcquisitionTimeoutException::class.java)
            assertThat(elapsedMs).isLessThan(2_000L)

            releaseLock.countDown()
            holderFuture.get(5, TimeUnit.SECONDS)
        } finally {
            releaseLock.countDown()
            executor.shutdownNow()
        }
    }

    @Test
    fun `FOR UPDATE SKIP LOCKED claims every payout job strictly once across 10 concurrent workers`() {
        val now = clock.instant()
        val jobs = (1..100).map { idx ->
            PayoutJobEntity(
                payload = """{"payoutIndex":$idx}""",
                createdAt = now.plusMillis(idx.toLong()),
            )
        }
        payoutJobRepository.saveAllAndFlush(jobs)

        val claimedByWorkers = CopyOnWriteArrayList<UUID>()

        val result = ConcurrencyHarness.runConcurrently(threads = 10) { workerIdx ->
            val workerId = "worker-$workerIdx"
            var totalClaimed = 0
            while (true) {
                val batch = payoutJobWorker.claimAndCompleteBatch(workerId = workerId, batchSize = 5)
                if (batch.isEmpty()) break
                claimedByWorkers.addAll(batch)
                totalClaimed += batch.size
            }
            totalClaimed
        }

        assertThat(result.failureCount).isZero()
        assertThat(claimedByWorkers).hasSize(100)
        assertThat(claimedByWorkers.toSet()).hasSize(100)

        val persisted = payoutJobRepository.findAll()
        assertThat(persisted).allSatisfy { job ->
            assertThat(job.status).isEqualTo(PayoutJobStatus.COMPLETED)
            assertThat(job.attempts).isEqualTo(1)
            assertThat(job.workerId).isNotBlank()
        }
    }

    @Test
    fun `compares pessimistic vs optimistic locking under low and high contention`() {
        // Low contention: 10 distinct accounts, 1 debit each
        val lowPessimisticAccounts = (1..10).map { createAccount(balanceMinor = 10_000L) }
        val lowPessimistic = ConcurrencyHarness.runConcurrently(10) { idx ->
            pessimisticAccountService.debit(lowPessimisticAccounts[idx].id, Money.of(1_000L, "USD"))
        }

        val lowOptimisticAccounts = (1..10).map { createAccount(balanceMinor = 10_000L) }
        val lowOptimistic = ConcurrencyHarness.runConcurrently(10) { idx ->
            optimisticAccountService.debit(lowOptimisticAccounts[idx].id, Money.of(1_000L, "USD"))
        }

        // High contention: 1 hot account, 20 simultaneous debits
        val hotPessimistic = createAccount(balanceMinor = 100_000L)
        val highPessimistic = ConcurrencyHarness.runConcurrently(20) {
            pessimisticAccountService.debit(hotPessimistic.id, Money.of(1_000L, "USD"), Duration.ofSeconds(10))
        }

        val hotOptimistic = createAccount(balanceMinor = 100_000L)
        val highOptimistic = ConcurrencyHarness.runConcurrently(20) {
            optimisticAccountService.debit(hotOptimistic.id, Money.of(1_000L, "USD"), maxAttempts = 40)
        }

        val lowOptRetries = lowOptimistic.successes().sumOf { it.attempts - 1 }
        val highOptRetries = highOptimistic.successes().sumOf { it.attempts - 1 }

        logger.info(
            "Benchmark summary | Low contention (10 accounts): pessimistic={}ms, optimistic={}ms (retries={}) | " +
                "High contention (1 hot account, 20 threads): pessimistic={}ms, optimistic={}ms (retries={})",
            lowPessimistic.elapsed.toMillis(),
            lowOptimistic.elapsed.toMillis(),
            lowOptRetries,
            highPessimistic.elapsed.toMillis(),
            highOptimistic.elapsed.toMillis(),
            highOptRetries,
        )

        assertThat(lowPessimistic.successCount).isEqualTo(10)
        assertThat(lowOptimistic.successCount).isEqualTo(10)
        assertThat(lowOptRetries).isZero()
        assertThat(highPessimistic.successCount).isEqualTo(20)
        assertThat(highOptimistic.successCount).isEqualTo(20)
        assertThat(highOptRetries).isGreaterThan(0)
        assertThat(accountRepository.findById(hotPessimistic.id).orElseThrow().balanceMinor).isEqualTo(80_000L)
        assertThat(accountRepository.findById(hotOptimistic.id).orElseThrow().balanceMinor).isEqualTo(80_000L)
    }

    private fun createAccount(balanceMinor: Long, currency: String = "USD"): AccountEntity =
        accountRepository.saveAndFlush(
            AccountEntity(
                ownerId = "owner-${UUID.randomUUID().toString().take(8)}",
                balanceMinor = balanceMinor,
                currency = currency,
                createdAt = clock.instant(),
            ),
        )

    private fun hasPostgresSqlState(ex: Throwable, expectedSqlState: String): Boolean {
        var current: Throwable? = ex
        while (current != null) {
            if (current is SQLException && current.sqlState == expectedSqlState) {
                return true
            }
            current = current.cause
        }
        return false
    }
}
