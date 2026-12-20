package io.fintech.patterns.common.money

import java.math.BigDecimal
import java.util.Currency

/**
 * Exact monetary amount stored as integer minor units (e.g., cents for USD/EUR) paired with an ISO-4217 [Currency].
 *
 * Avoids IEEE-754 floating-point drift and enforces explicit currency compatibility on all arithmetic operations.
 */
class Money(
    val minorUnits: Long,
    val currency: Currency,
) : Comparable<Money> {

    val currencyCode: String
        get() = currency.currencyCode

    val isPositive: Boolean
        get() = minorUnits > 0L

    val isZero: Boolean
        get() = minorUnits == 0L

    val isNegative: Boolean
        get() = minorUnits < 0L

    operator fun plus(other: Money): Money {
        requireSameCurrency(other)
        return Money(Math.addExact(minorUnits, other.minorUnits), currency)
    }

    operator fun minus(other: Money): Money {
        requireSameCurrency(other)
        return Money(Math.subtractExact(minorUnits, other.minorUnits), currency)
    }

    operator fun unaryMinus(): Money = Money(Math.negateExact(minorUnits), currency)

    fun requirePositive(): Money {
        require(minorUnits > 0L) { "Monetary amount must be strictly positive, got $this" }
        return this
    }

    fun requireNonNegative(): Money {
        require(minorUnits >= 0L) { "Monetary amount must be non-negative, got $this" }
        return this
    }

    override fun compareTo(other: Money): Int {
        requireSameCurrency(other)
        return minorUnits.compareTo(other.minorUnits)
    }

    fun toMajorUnitBigDecimal(): BigDecimal {
        val fractionDigits = currency.defaultFractionDigits.coerceAtLeast(0)
        return BigDecimal.valueOf(minorUnits, fractionDigits)
    }

    fun toFormattedString(): String = "${toMajorUnitBigDecimal().toPlainString()} $currencyCode"

    private fun requireSameCurrency(other: Money) {
        if (currency != other.currency) {
            throw CurrencyMismatchException(currencyCode, other.currencyCode)
        }
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Money) return false
        return minorUnits == other.minorUnits && currency == other.currency
    }

    override fun hashCode(): Int {
        var result = minorUnits.hashCode()
        result = 31 * result + currency.hashCode()
        return result
    }

    override fun toString(): String = toFormattedString()

    companion object {
        fun of(minorUnits: Long, currencyCode: String): Money =
            Money(minorUnits, Currency.getInstance(currencyCode.uppercase()))

        fun zero(currencyCode: String): Money = of(0L, currencyCode)
    }
}

class CurrencyMismatchException(
    val expectedCurrency: String,
    val actualCurrency: String,
) : IllegalArgumentException("Currency mismatch: expected $expectedCurrency but got $actualCurrency")
