package io.fintech.patterns.common.money

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.math.BigDecimal

class MoneyTest {

    @Test
    fun `performs exact minor-unit arithmetic without floating point drift`() {
        val tenCents = Money.of(10, "USD")
        val twentyCents = Money.of(20, "USD")

        val sum = tenCents + twentyCents

        assertThat(sum).isEqualTo(Money.of(30, "USD"))
        assertThat(sum.toMajorUnitBigDecimal()).isEqualByComparingTo(BigDecimal("0.30"))
        assertThat(sum.toFormattedString()).isEqualTo("0.30 USD")
    }

    @Test
    fun `respects zero-decimal and three-decimal ISO-4217 currencies`() {
        assertThat(Money.of(500, "JPY").toFormattedString()).isEqualTo("500 JPY")
        assertThat(Money.of(1250, "KWD").toFormattedString()).isEqualTo("1.250 KWD")
    }

    @Test
    fun `rejects arithmetic and comparison across different currencies`() {
        val usd = Money.of(100, "USD")
        val eur = Money.of(100, "EUR")

        assertThatThrownBy { usd + eur }.isInstanceOf(CurrencyMismatchException::class.java)
        assertThatThrownBy { usd - eur }.isInstanceOf(CurrencyMismatchException::class.java)
        assertThatThrownBy { usd.compareTo(eur) }.isInstanceOf(CurrencyMismatchException::class.java)
    }

    @Test
    fun `guards against long overflow`() {
        val max = Money.of(Long.MAX_VALUE, "USD")
        val oneCent = Money.of(1, "USD")

        assertThatThrownBy { max + oneCent }.isInstanceOf(ArithmeticException::class.java)
    }
}
