package io.fintech.patterns.locking.domain

import io.fintech.patterns.common.error.InsufficientFundsException
import io.fintech.patterns.common.money.CurrencyMismatchException
import io.fintech.patterns.common.money.Money
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID

class AccountEntityTest {

    private val now = Instant.parse("2026-12-20T12:00:00Z")

    @Test
    fun `debits and credits update balance and timestamp accurately`() {
        val account = AccountEntity(
            ownerId = "user-1",
            balanceMinor = 10_000L,
            currency = "EUR",
            createdAt = now,
        )
        val later = now.plusSeconds(60)

        account.debit(Money.of(2_500L, "EUR"), later)
        account.credit(Money.of(500L, "EUR"), later.plusSeconds(10))

        assertThat(account.balance()).isEqualTo(Money.of(8_000L, "EUR"))
        assertThat(account.updatedAt).isEqualTo(later.plusSeconds(10))
    }

    @Test
    fun `rejects debit exceeding available balance`() {
        val account = AccountEntity(
            ownerId = "user-1",
            balanceMinor = 500L,
            currency = "USD",
            createdAt = now,
        )

        assertThatThrownBy { account.debit(Money.of(501L, "USD"), now) }
            .isInstanceOf(InsufficientFundsException::class.java)
        assertThat(account.balanceMinor).isEqualTo(500L)
    }

    @Test
    fun `rejects currency mismatch on debit or credit`() {
        val account = AccountEntity(
            ownerId = "user-1",
            balanceMinor = 1_000L,
            currency = "EUR",
            createdAt = now,
        )

        assertThatThrownBy { account.debit(Money.of(100L, "USD"), now) }
            .isInstanceOf(CurrencyMismatchException::class.java)
    }

    @Test
    fun `uses stable UUID identity for equals and hashCode across mutable field changes`() {
        val id = UUID.randomUUID()
        val first = AccountEntity(id = id, ownerId = "owner-1", balanceMinor = 1_000L, currency = "USD", createdAt = now)
        val second = AccountEntity(id = id, ownerId = "owner-1", balanceMinor = 5_000L, currency = "USD", createdAt = now)

        val set = hashSetOf(first)
        first.debit(Money.of(100L, "USD"), now.plusSeconds(5))

        assertThat(first).isEqualTo(second)
        assertThat(first.hashCode()).isEqualTo(second.hashCode())
        assertThat(set).contains(first)
    }
}
