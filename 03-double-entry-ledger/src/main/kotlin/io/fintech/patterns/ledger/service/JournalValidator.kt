package io.fintech.patterns.ledger.service

import io.fintech.patterns.common.error.UnprocessableEntityException
import io.fintech.patterns.common.money.Money
import io.fintech.patterns.ledger.domain.PostingDirection
import java.util.UUID

data class PostingLeg(
    val accountId: UUID,
    val direction: PostingDirection,
    val amount: Money,
)

/**
 * Pure domain validator enforcing double-entry invariants prior to database persistence.
 *
 * PostgreSQL's `DEFERRABLE INITIALLY DEFERRED` trigger (`trg_postings_balanced_journal`) enforces
 * the same invariants at `COMMIT` time as an unbypassable last line of defense.
 */
object JournalValidator {

    fun validateLegs(legs: List<PostingLeg>) {
        if (legs.size < 2) {
            throw UnprocessableEntityException(
                message = "A double-entry journal must contain at least 2 legs (got ${legs.size})",
                errorCode = "INVALID_JOURNAL_LEGS",
            )
        }

        legs.forEach { leg ->
            if (!leg.amount.isPositive) {
                throw UnprocessableEntityException(
                    message = "Posting amount must be strictly positive, got ${leg.amount}",
                    errorCode = "INVALID_POSTING_AMOUNT",
                )
            }
        }

        val byCurrency = legs.groupBy { it.amount.currencyCode }
        for ((currency, currencyLegs) in byCurrency) {
            val debits = currencyLegs
                .filter { it.direction == PostingDirection.DEBIT }
                .fold(0L) { acc, leg -> Math.addExact(acc, leg.amount.minorUnits) }
            val credits = currencyLegs
                .filter { it.direction == PostingDirection.CREDIT }
                .fold(0L) { acc, leg -> Math.addExact(acc, leg.amount.minorUnits) }

            if (debits != credits) {
                throw UnprocessableEntityException(
                    message = "Unbalanced journal entry for $currency: total debits ($debits) != total credits ($credits)",
                    errorCode = "UNBALANCED_JOURNAL_ENTRY",
                )
            }
        }
    }
}
