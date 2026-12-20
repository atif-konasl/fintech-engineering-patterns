package io.fintech.patterns.ledger

import io.fintech.patterns.common.error.ConflictException
import io.fintech.patterns.common.money.Money
import io.fintech.patterns.common.test.ConcurrencyHarness
import io.fintech.patterns.common.test.PostgresTestContainerConfig
import io.fintech.patterns.ledger.domain.AccountType
import io.fintech.patterns.ledger.domain.JournalEntryEntity
import io.fintech.patterns.ledger.domain.PostingDirection
import io.fintech.patterns.ledger.domain.PostingEntity
import io.fintech.patterns.ledger.repository.JournalEntryRepository
import io.fintech.patterns.ledger.repository.PostingRepository
import io.fintech.patterns.ledger.service.LedgerService
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.dao.DataAccessException
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.time.Instant
import java.util.UUID

@SpringBootTest
@Import(PostgresTestContainerConfig::class)
class DoubleEntryLedgerIntegrationTest {

    @Autowired
    private lateinit var ledgerService: LedgerService

    @Autowired
    private lateinit var journalEntryRepository: JournalEntryRepository

    @Autowired
    private lateinit var postingRepository: PostingRepository

    @Autowired
    private lateinit var jdbcTemplate: JdbcTemplate

    @Autowired
    private lateinit var transactionManager: PlatformTransactionManager

    @Autowired
    private lateinit var clock: Clock

    @Test
    fun `posts 3-leg payment with platform fee and computes exact normal balances`() {
        val suffix = UUID.randomUUID().toString().take(8)
        val customerCash = ledgerService.createAccount("ASSET:CASH:$suffix", "Customer Cash", AccountType.ASSET, "EUR")
        val merchantPayable = ledgerService.createAccount("LIAB:MERCHANT:$suffix", "Merchant Payable", AccountType.LIABILITY, "EUR")
        val feeRevenue = ledgerService.createAccount("REV:FEE:$suffix", "Platform Fee", AccountType.REVENUE, "EUR")

        val posted = ledgerService.postPaymentWithFee(
            externalRef = "pay-$suffix",
            customerClearingAccountId = customerCash.id,
            merchantPayableAccountId = merchantPayable.id,
            platformFeeRevenueAccountId = feeRevenue.id,
            grossAmount = Money.of(10_000L, "EUR"),
            feeAmount = Money.of(290L, "EUR"),
        )

        assertThat(posted.postings).hasSize(3)
        assertThat(ledgerService.getAccountBalance(customerCash.id).balanceMinor).isEqualTo(10_000L)
        assertThat(ledgerService.getAccountBalance(merchantPayable.id).balanceMinor).isEqualTo(9_710L)
        assertThat(ledgerService.getAccountBalance(feeRevenue.id).balanceMinor).isEqualTo(290L)
        assertThat(ledgerService.getTrialBalance("EUR").isBalanced).isTrue()
    }

    @Test
    fun `PostgreSQL DEFERRABLE trigger rejects unbalanced journal entry even when bypassing service validation`() {
        val suffix = UUID.randomUUID().toString().take(8)
        val acctA = ledgerService.createAccount("ASSET:A:$suffix", "Account A", AccountType.ASSET, "USD")
        val acctB = ledgerService.createAccount("LIAB:B:$suffix", "Account B", AccountType.LIABILITY, "USD")
        val tx = TransactionTemplate(transactionManager)

        // Attempt to commit 1000 DEBIT vs 900 CREDIT directly through repositories (bypassing JournalValidator)
        assertThatThrownBy {
            tx.executeWithoutResult {
                val now = clock.instant()
                val entry = journalEntryRepository.save(
                    JournalEntryEntity(
                        externalRef = "unbalanced-$suffix",
                        description = "Deliberately unbalanced",
                        postedAt = now,
                    ),
                )
                postingRepository.saveAll(
                    listOf(
                        PostingEntity(journalEntry = entry, account = acctA, direction = PostingDirection.DEBIT, amountMinor = 1_000L, currency = "USD", createdAt = now),
                        PostingEntity(journalEntry = entry, account = acctB, direction = PostingDirection.CREDIT, amountMinor = 900L, currency = "USD", createdAt = now),
                    ),
                )
            }
        }.isInstanceOf(DataIntegrityViolationException::class.java)

        assertThat(journalEntryRepository.findByExternalRef("unbalanced-$suffix")).isNull()
    }

    @Test
    fun `PostgreSQL immutability trigger blocks direct UPDATE and DELETE on ledger tables`() {
        val suffix = UUID.randomUUID().toString().take(8)
        val cash = ledgerService.createAccount("ASSET:IMM:$suffix", "Cash", AccountType.ASSET, "USD")
        val merchant = ledgerService.createAccount("LIAB:IMM:$suffix", "Merchant", AccountType.LIABILITY, "USD")
        val fee = ledgerService.createAccount("REV:IMM:$suffix", "Fee", AccountType.REVENUE, "USD")

        val posted = ledgerService.postPaymentWithFee(
            externalRef = "imm-$suffix",
            customerClearingAccountId = cash.id,
            merchantPayableAccountId = merchant.id,
            platformFeeRevenueAccountId = fee.id,
            grossAmount = Money.of(5_000L, "USD"),
            feeAmount = Money.of(100L, "USD"),
        )

        val firstPostingId = posted.postings.first().id

        assertThatThrownBy {
            jdbcTemplate.update("UPDATE postings SET amount_minor = 1 WHERE id = ?", firstPostingId)
        }.isInstanceOf(DataAccessException::class.java)
            .hasMessageContaining("strictly immutable")

        assertThatThrownBy {
            jdbcTemplate.update("DELETE FROM postings WHERE id = ?", firstPostingId)
        }.isInstanceOf(DataAccessException::class.java)
            .hasMessageContaining("strictly immutable")

        assertThatThrownBy {
            jdbcTemplate.update("UPDATE journal_entries SET description = 'tampered' WHERE id = ?", posted.entry.id)
        }.isInstanceOf(DataAccessException::class.java)
            .hasMessageContaining("strictly immutable")

        assertThatThrownBy {
            jdbcTemplate.update("DELETE FROM journal_entries WHERE id = ?", posted.entry.id)
        }.isInstanceOf(DataAccessException::class.java)
            .hasMessageContaining("strictly immutable")
    }

    @Test
    fun `PostgreSQL trigger rejects posting currency that does not match ledger account currency`() {
        val suffix = UUID.randomUUID().toString().take(8)
        val usdAccount = ledgerService.createAccount("ASSET:USD:$suffix", "USD Cash", AccountType.ASSET, "USD")
        val eurAccount = ledgerService.createAccount("LIAB:EUR:$suffix", "EUR Merchant", AccountType.LIABILITY, "EUR")
        val tx = TransactionTemplate(transactionManager)

        assertThatThrownBy {
            tx.executeWithoutResult {
                val now = clock.instant()
                val entry = journalEntryRepository.save(
                    JournalEntryEntity(externalRef = "mismatch-$suffix", description = "Wrong currency", postedAt = now),
                )
                postingRepository.saveAllAndFlush(
                    listOf(
                        PostingEntity(journalEntry = entry, account = usdAccount, direction = PostingDirection.DEBIT, amountMinor = 1_000L, currency = "EUR", createdAt = now),
                        PostingEntity(journalEntry = entry, account = eurAccount, direction = PostingDirection.CREDIT, amountMinor = 1_000L, currency = "EUR", createdAt = now),
                    ),
                )
            }
        }.isInstanceOf(DataAccessException::class.java)
            .hasMessageContaining("Currency mismatch")
    }

    @Test
    fun `reversing a journal entry zeroes balances and blocks double reversal`() {
        val suffix = UUID.randomUUID().toString().take(8)
        val cash = ledgerService.createAccount("ASSET:REV:$suffix", "Cash", AccountType.ASSET, "GBP")
        val merchant = ledgerService.createAccount("LIAB:REV:$suffix", "Merchant", AccountType.LIABILITY, "GBP")
        val fee = ledgerService.createAccount("REV:REV:$suffix", "Fee", AccountType.REVENUE, "GBP")

        val original = ledgerService.postPaymentWithFee(
            externalRef = "orig-$suffix",
            customerClearingAccountId = cash.id,
            merchantPayableAccountId = merchant.id,
            platformFeeRevenueAccountId = fee.id,
            grossAmount = Money.of(20_000L, "GBP"),
            feeAmount = Money.of(500L, "GBP"),
        )

        val reversal = ledgerService.reverseJournalEntry(
            originalEntryId = original.entry.id,
            reversalExternalRef = "rev-$suffix",
            reason = "Customer chargeback",
        )

        assertThat(reversal.entry.reversesEntryId).isEqualTo(original.entry.id)
        assertThat(ledgerService.getAccountBalance(cash.id).balanceMinor).isZero()
        assertThat(ledgerService.getAccountBalance(merchant.id).balanceMinor).isZero()
        assertThat(ledgerService.getAccountBalance(fee.id).balanceMinor).isZero()

        // Double reversal is rejected cleanly
        assertThatThrownBy {
            ledgerService.reverseJournalEntry(
                originalEntryId = original.entry.id,
                reversalExternalRef = "rev-again-$suffix",
                reason = "Duplicate reversal attempt",
            )
        }.isInstanceOf(ConflictException::class.java)
    }

    @Test
    fun `reconstructs historical account balances as of any timestamp`() {
        val suffix = UUID.randomUUID().toString().take(8)
        val cash = ledgerService.createAccount("ASSET:HIST:$suffix", "Cash", AccountType.ASSET, "EUR")
        val merchant = ledgerService.createAccount("LIAB:HIST:$suffix", "Merchant", AccountType.LIABILITY, "EUR")
        val fee = ledgerService.createAccount("REV:HIST:$suffix", "Fee", AccountType.REVENUE, "EUR")

        val t1 = Instant.parse("2026-01-01T10:00:00Z")
        val t2 = Instant.parse("2026-01-02T10:00:00Z")
        val t3 = Instant.parse("2026-01-03T10:00:00Z")

        ledgerService.postPaymentWithFee("hist-1-$suffix", cash.id, merchant.id, fee.id, Money.of(1_000L, "EUR"), Money.of(50L, "EUR"), postedAt = t1)
        ledgerService.postPaymentWithFee("hist-2-$suffix", cash.id, merchant.id, fee.id, Money.of(2_000L, "EUR"), Money.of(100L, "EUR"), postedAt = t2)
        ledgerService.postPaymentWithFee("hist-3-$suffix", cash.id, merchant.id, fee.id, Money.of(3_000L, "EUR"), Money.of(150L, "EUR"), postedAt = t3)

        assertThat(ledgerService.getAccountBalance(merchant.id, asOf = t1).balanceMinor).isEqualTo(950L)
        assertThat(ledgerService.getAccountBalance(merchant.id, asOf = t2).balanceMinor).isEqualTo(2_850L)
        assertThat(ledgerService.getAccountBalance(merchant.id, asOf = t3).balanceMinor).isEqualTo(5_700L)
    }

    @Test
    fun `preserves global trial balance invariant across 30 concurrent multi-leg postings`() {
        val suffix = UUID.randomUUID().toString().take(8)
        val cash = ledgerService.createAccount("ASSET:CONC:$suffix", "Cash", AccountType.ASSET, "CHF")
        val merchant = ledgerService.createAccount("LIAB:CONC:$suffix", "Merchant", AccountType.LIABILITY, "CHF")
        val fee = ledgerService.createAccount("REV:CONC:$suffix", "Fee", AccountType.REVENUE, "CHF")

        val result = ConcurrencyHarness.runConcurrently(threads = 30) { idx ->
            ledgerService.postPaymentWithFee(
                externalRef = "conc-$suffix-$idx",
                customerClearingAccountId = cash.id,
                merchantPayableAccountId = merchant.id,
                platformFeeRevenueAccountId = fee.id,
                grossAmount = Money.of(1_000L, "CHF"),
                feeAmount = Money.of(25L, "CHF"),
            )
        }

        val trialBalance = ledgerService.getTrialBalance("CHF")

        assertThat(result.successCount).isEqualTo(30)
        assertThat(result.failureCount).isZero()
        assertThat(ledgerService.getAccountBalance(cash.id).balanceMinor).isEqualTo(30_000L)
        assertThat(ledgerService.getAccountBalance(merchant.id).balanceMinor).isEqualTo(29_250L)
        assertThat(ledgerService.getAccountBalance(fee.id).balanceMinor).isEqualTo(750L)
        assertThat(trialBalance.isBalanced).isTrue()
        assertThat(trialBalance.totalDebitsMinor).isEqualTo(trialBalance.totalCreditsMinor)
    }
}
