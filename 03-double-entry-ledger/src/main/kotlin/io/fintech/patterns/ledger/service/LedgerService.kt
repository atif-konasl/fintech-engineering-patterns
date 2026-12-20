package io.fintech.patterns.ledger.service

import io.fintech.patterns.common.error.ConflictException
import io.fintech.patterns.common.error.ResourceNotFoundException
import io.fintech.patterns.common.money.CurrencyMismatchException
import io.fintech.patterns.common.money.Money
import io.fintech.patterns.ledger.domain.AccountType
import io.fintech.patterns.ledger.domain.JournalEntryEntity
import io.fintech.patterns.ledger.domain.LedgerAccountEntity
import io.fintech.patterns.ledger.domain.PostingDirection
import io.fintech.patterns.ledger.domain.PostingEntity
import io.fintech.patterns.ledger.repository.JournalEntryRepository
import io.fintech.patterns.ledger.repository.LedgerAccountRepository
import io.fintech.patterns.ledger.repository.PostingRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.util.UUID

data class PostedJournal(
    val entry: JournalEntryEntity,
    val postings: List<PostingEntity>,
)

data class AccountBalance(
    val accountId: UUID,
    val accountCode: String,
    val accountType: AccountType,
    val currency: String,
    val totalDebitsMinor: Long,
    val totalCreditsMinor: Long,
    val balanceMinor: Long,
    val asOf: Instant?,
)

data class TrialBalance(
    val currency: String,
    val totalDebitsMinor: Long,
    val totalCreditsMinor: Long,
) {
    val isBalanced: Boolean
        get() = totalDebitsMinor == totalCreditsMinor
}

@Service
class LedgerService(
    private val accountRepository: LedgerAccountRepository,
    private val journalEntryRepository: JournalEntryRepository,
    private val postingRepository: PostingRepository,
    private val clock: Clock,
) {
    @Transactional
    fun createAccount(
        code: String,
        name: String,
        accountType: AccountType,
        currency: String,
    ): LedgerAccountEntity {
        val normalizedCurrency = Money.zero(currency).currencyCode
        if (accountRepository.findByCode(code) != null) {
            throw ConflictException("Ledger account with code '$code' already exists", "DUPLICATE_ACCOUNT_CODE")
        }
        return accountRepository.saveAndFlush(
            LedgerAccountEntity(
                code = code,
                name = name,
                accountType = accountType,
                currency = normalizedCurrency,
                createdAt = clock.instant(),
            ),
        )
    }

    @Transactional
    fun postJournalEntry(
        externalRef: String,
        description: String,
        legs: List<PostingLeg>,
        postedAt: Instant = clock.instant(),
    ): PostedJournal {
        JournalValidator.validateLegs(legs)

        if (journalEntryRepository.findByExternalRef(externalRef) != null) {
            throw ConflictException("Journal entry with externalRef '$externalRef' already exists", "DUPLICATE_JOURNAL_REF")
        }

        val accountIds = legs.map { it.accountId }.toSet()
        val accountsById = accountRepository.findAllById(accountIds).associateBy { it.id }

        val entry = journalEntryRepository.save(
            JournalEntryEntity(
                externalRef = externalRef,
                description = description,
                postedAt = postedAt,
            ),
        )

        val postings = legs.map { leg ->
            val account = accountsById[leg.accountId]
                ?: throw ResourceNotFoundException("Ledger account ${leg.accountId} not found")
            if (account.currency != leg.amount.currencyCode) {
                throw CurrencyMismatchException(account.currency, leg.amount.currencyCode)
            }
            PostingEntity(
                journalEntry = entry,
                account = account,
                direction = leg.direction,
                amountMinor = leg.amount.minorUnits,
                currency = leg.amount.currencyCode,
                createdAt = postedAt,
            )
        }

        val savedPostings = postingRepository.saveAllAndFlush(postings)
        return PostedJournal(entry = entry, postings = savedPostings)
    }

    /**
     * Convenience helper for the canonical 3-leg FinTech payment capture:
     * - DEBIT customer/acquirer receivable (`grossAmount`)
     * - CREDIT merchant payable (`grossAmount - feeAmount`)
     * - CREDIT platform fee revenue (`feeAmount`)
     */
    @Transactional
    fun postPaymentWithFee(
        externalRef: String,
        customerClearingAccountId: UUID,
        merchantPayableAccountId: UUID,
        platformFeeRevenueAccountId: UUID,
        grossAmount: Money,
        feeAmount: Money,
        postedAt: Instant = clock.instant(),
    ): PostedJournal {
        grossAmount.requirePositive()
        feeAmount.requirePositive()
        val netMerchantAmount = (grossAmount - feeAmount).requirePositive()

        return postJournalEntry(
            externalRef = externalRef,
            description = "Payment capture $externalRef (gross=$grossAmount, fee=$feeAmount)",
            legs = listOf(
                PostingLeg(customerClearingAccountId, PostingDirection.DEBIT, grossAmount),
                PostingLeg(merchantPayableAccountId, PostingDirection.CREDIT, netMerchantAmount),
                PostingLeg(platformFeeRevenueAccountId, PostingDirection.CREDIT, feeAmount),
            ),
            postedAt = postedAt,
        )
    }

    /**
     * Corrects an already-posted journal entry without mutating any existing row by appending
     * an equal-and-opposite reversing journal entry linked via `reverses_entry_id`.
     */
    @Transactional
    fun reverseJournalEntry(
        originalEntryId: UUID,
        reversalExternalRef: String,
        reason: String,
        postedAt: Instant = clock.instant(),
    ): PostedJournal {
        val original = journalEntryRepository.findById(originalEntryId)
            .orElseThrow { ResourceNotFoundException("Journal entry $originalEntryId not found") }

        if (journalEntryRepository.existsByReversesEntryId(original.id)) {
            throw ConflictException(
                message = "Journal entry ${original.id} has already been reversed",
                errorCode = "JOURNAL_ALREADY_REVERSED",
            )
        }

        val originalPostings = postingRepository.findAllByJournalEntryIdWithAccount(original.id)
        require(originalPostings.size >= 2) { "Cannot reverse journal entry ${original.id} with fewer than 2 postings" }

        val reversalEntry = journalEntryRepository.save(
            JournalEntryEntity(
                externalRef = reversalExternalRef,
                description = "Reversal of ${original.externalRef}: $reason",
                reversesEntryId = original.id,
                postedAt = postedAt,
            ),
        )

        val oppositePostings = originalPostings.map { posting ->
            PostingEntity(
                journalEntry = reversalEntry,
                account = posting.account,
                direction = posting.direction.opposite(),
                amountMinor = posting.amountMinor,
                currency = posting.currency,
                createdAt = postedAt,
            )
        }

        val saved = postingRepository.saveAllAndFlush(oppositePostings)
        return PostedJournal(entry = reversalEntry, postings = saved)
    }

    @Transactional(readOnly = true)
    fun getAccountBalance(accountId: UUID, asOf: Instant? = null): AccountBalance {
        val account = accountRepository.findById(accountId)
            .orElseThrow { ResourceNotFoundException("Ledger account $accountId not found") }

        val totals = if (asOf == null) {
            postingRepository.sumTotalsForAccount(accountId)
        } else {
            postingRepository.sumTotalsForAccountAsOf(accountId, asOf)
        }

        return AccountBalance(
            accountId = account.id,
            accountCode = account.code,
            accountType = account.accountType,
            currency = account.currency,
            totalDebitsMinor = totals.totalDebits,
            totalCreditsMinor = totals.totalCredits,
            balanceMinor = account.accountType.normalBalance(totals.totalDebits, totals.totalCredits),
            asOf = asOf,
        )
    }

    @Transactional(readOnly = true)
    fun getTrialBalance(currency: String): TrialBalance {
        val normalized = Money.zero(currency).currencyCode
        val totals = postingRepository.sumTrialBalanceForCurrency(normalized)
        return TrialBalance(
            currency = normalized,
            totalDebitsMinor = totals.totalDebits,
            totalCreditsMinor = totals.totalCredits,
        )
    }
}
