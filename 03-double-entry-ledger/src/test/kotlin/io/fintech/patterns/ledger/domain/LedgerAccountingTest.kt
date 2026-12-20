package io.fintech.patterns.ledger.domain

import io.fintech.patterns.common.error.UnprocessableEntityException
import io.fintech.patterns.common.money.Money
import io.fintech.patterns.ledger.service.JournalValidator
import io.fintech.patterns.ledger.service.PostingLeg
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.util.UUID

class LedgerAccountingTest {

    @Test
    fun `applies debit-normal and credit-normal balance sign conventions`() {
        assertThat(AccountType.ASSET.normalBalance(totalDebitsMinor = 10_000, totalCreditsMinor = 2_500)).isEqualTo(7_500)
        assertThat(AccountType.EXPENSE.normalBalance(totalDebitsMinor = 3_000, totalCreditsMinor = 500)).isEqualTo(2_500)

        assertThat(AccountType.LIABILITY.normalBalance(totalDebitsMinor = 1_000, totalCreditsMinor = 9_000)).isEqualTo(8_000)
        assertThat(AccountType.EQUITY.normalBalance(totalDebitsMinor = 0, totalCreditsMinor = 50_000)).isEqualTo(50_000)
        assertThat(AccountType.REVENUE.normalBalance(totalDebitsMinor = 200, totalCreditsMinor = 1_200)).isEqualTo(1_000)
    }

    @Test
    fun `flips posting direction cleanly for reversals`() {
        assertThat(PostingDirection.DEBIT.opposite()).isEqualTo(PostingDirection.CREDIT)
        assertThat(PostingDirection.CREDIT.opposite()).isEqualTo(PostingDirection.DEBIT)
    }

    @Test
    fun `accepts balanced multi-leg payment with fee`() {
        val legs = listOf(
            PostingLeg(UUID.randomUUID(), PostingDirection.DEBIT, Money.of(10_000, "EUR")),
            PostingLeg(UUID.randomUUID(), PostingDirection.CREDIT, Money.of(9_750, "EUR")),
            PostingLeg(UUID.randomUUID(), PostingDirection.CREDIT, Money.of(250, "EUR")),
        )

        assertThatCode { JournalValidator.validateLegs(legs) }.doesNotThrowAnyException()
    }

    @Test
    fun `rejects single-leg, zero-amount, and unbalanced journals`() {
        val acctA = UUID.randomUUID()
        val acctB = UUID.randomUUID()

        assertThatThrownBy {
            JournalValidator.validateLegs(listOf(PostingLeg(acctA, PostingDirection.DEBIT, Money.of(100, "USD"))))
        }.isInstanceOf(UnprocessableEntityException::class.java)

        assertThatThrownBy {
            JournalValidator.validateLegs(
                listOf(
                    PostingLeg(acctA, PostingDirection.DEBIT, Money.of(0, "USD")),
                    PostingLeg(acctB, PostingDirection.CREDIT, Money.of(0, "USD")),
                ),
            )
        }.isInstanceOf(UnprocessableEntityException::class.java)

        assertThatThrownBy {
            JournalValidator.validateLegs(
                listOf(
                    PostingLeg(acctA, PostingDirection.DEBIT, Money.of(1_000, "USD")),
                    PostingLeg(acctB, PostingDirection.CREDIT, Money.of(999, "USD")),
                ),
            )
        }.isInstanceOf(UnprocessableEntityException::class.java)
            .hasMessageContaining("Unbalanced journal entry")
    }
}
