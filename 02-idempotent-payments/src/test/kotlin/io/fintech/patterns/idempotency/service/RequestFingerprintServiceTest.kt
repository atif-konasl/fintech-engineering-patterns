package io.fintech.patterns.idempotency.service

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class RequestFingerprintServiceTest {

    private val service = RequestFingerprintService(jacksonObjectMapper())

    @Test
    fun `produces identical 64-char SHA-256 hash regardless of JSON map key ordering`() {
        val payloadA = mapOf(
            "amountMinor" to 5000,
            "currency" to "EUR",
            "nested" to mapOf("b" to 2, "a" to 1),
        )
        val payloadB = mapOf(
            "nested" to mapOf("a" to 1, "b" to 2),
            "currency" to "EUR",
            "amountMinor" to 5000,
        )

        val hashA = service.fingerprint("POST", "/api/v1/payments", payloadA)
        val hashB = service.fingerprint("post", "/api/v1/payments", payloadB)

        assertThat(hashA).hasSize(64)
        assertThat(hashA).isEqualTo(hashB)
    }

    @Test
    fun `produces different hashes when amount, currency, method, or path changes`() {
        val base = CreatePaymentCommand("acct-1", "acct-2", 5000, "USD")
        val differentAmount = base.copy(amountMinor = 5001)
        val differentCurrency = base.copy(currency = "EUR")

        val baseHash = service.fingerprint("POST", "/api/v1/payments", base)

        assertThat(service.fingerprint("POST", "/api/v1/payments", differentAmount)).isNotEqualTo(baseHash)
        assertThat(service.fingerprint("POST", "/api/v1/payments", differentCurrency)).isNotEqualTo(baseHash)
        assertThat(service.fingerprint("PUT", "/api/v1/payments", base)).isNotEqualTo(baseHash)
        assertThat(service.fingerprint("POST", "/api/v1/refunds", base)).isNotEqualTo(baseHash)
    }
}
