package io.fintech.patterns.locking.domain

import io.fintech.patterns.common.error.InsufficientFundsException
import io.fintech.patterns.common.jpa.BaseEntity
import io.fintech.patterns.common.money.CurrencyMismatchException
import io.fintech.patterns.common.money.Money
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Table
import jakarta.persistence.Version
import java.time.Instant
import java.util.UUID

@Entity
@Table(name = "accounts")
class AccountEntity(
    id: UUID = UUID.randomUUID(),
    @Column(name = "owner_id", nullable = false, length = 64)
    val ownerId: String,
    @Column(name = "balance_minor", nullable = false)
    var balanceMinor: Long,
    @Column(name = "daily_limit_minor", nullable = false)
    var dailyLimitMinor: Long = 1_000_000L,
    @Column(name = "currency", nullable = false, length = 3)
    val currency: String,
    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant,
    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant = createdAt,
) : BaseEntity(id) {

    @Version
    @Column(name = "version", nullable = false)
    var version: Long = 0
        protected set

    fun balance(): Money = Money.of(balanceMinor, currency)

    fun debit(amount: Money, now: Instant) {
        amount.requirePositive()
        requireMatchingCurrency(amount)
        if (balanceMinor < amount.minorUnits) {
            throw InsufficientFundsException(
                "Account $id has insufficient funds: balance=$balanceMinor, requested=${amount.minorUnits} $currency",
            )
        }
        balanceMinor = Math.subtractExact(balanceMinor, amount.minorUnits)
        updatedAt = now
    }

    fun credit(amount: Money, now: Instant) {
        amount.requirePositive()
        requireMatchingCurrency(amount)
        balanceMinor = Math.addExact(balanceMinor, amount.minorUnits)
        updatedAt = now
    }

    fun updateDailyLimit(newDailyLimitMinor: Long, now: Instant) {
        require(newDailyLimitMinor >= 0L) { "Daily limit must be non-negative" }
        dailyLimitMinor = newDailyLimitMinor
        updatedAt = now
    }

    private fun requireMatchingCurrency(amount: Money) {
        if (!currency.equals(amount.currencyCode, ignoreCase = true)) {
            throw CurrencyMismatchException(currency, amount.currencyCode)
        }
    }
}
