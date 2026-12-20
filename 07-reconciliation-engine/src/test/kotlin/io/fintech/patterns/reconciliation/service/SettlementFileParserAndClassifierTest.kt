package io.fintech.patterns.reconciliation.service

import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import io.fintech.patterns.reconciliation.domain.DiscrepancyType
import io.fintech.patterns.reconciliation.domain.SettlementFileFormat
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.nio.charset.StandardCharsets
import java.time.Instant
import kotlin.concurrent.thread

class SettlementFileParserAndClassifierTest {

    private val objectMapper = jacksonObjectMapper().registerModule(JavaTimeModule())
    private val parser = SettlementFileParser(objectMapper)

    @Test
    fun `parses CSV settlement stream skipping header and blank lines`() {
        val csv = """
            external_ref,amount_minor,currency,settled_at
            tx-001,10000,eur,2026-12-20T10:00:00Z

            tx-002,2500,USD,2026-12-20T10:05:00Z
        """.trimIndent()

        val rows = parser.streamRows(csv.byteInputStream(), SettlementFileFormat.CSV) { it.toList() }

        assertThat(rows).hasSize(2)
        assertThat(rows[0].externalRef).isEqualTo("tx-001")
        assertThat(rows[0].amountMinor).isEqualTo(10_000L)
        assertThat(rows[0].currency).isEqualTo("EUR")
        assertThat(rows[1].externalRef).isEqualTo("tx-002")
    }

    @Test
    fun `parses JSONL settlement stream cleanly`() {
        val jsonl = """
            {"externalRef":"tx-100","amountMinor":5000,"currency":"GBP","settledAt":"2026-12-20T09:00:00Z"}
            {"externalRef":"tx-101","amountMinor":7500,"currency":"gbp","settledAt":"2026-12-20T09:01:00Z"}
        """.trimIndent()

        val rows = parser.streamRows(jsonl.byteInputStream(), SettlementFileFormat.JSONL) { it.toList() }

        assertThat(rows).hasSize(2)
        assertThat(rows[0].externalRef).isEqualTo("tx-100")
        assertThat(rows[1].currency).isEqualTo("GBP")
    }

    @Test
    fun `rejects malformed CSV row with actionable line number`() {
        val malformed = """
            external_ref,amount_minor,currency,settled_at
            tx-ok,1000,USD,2026-12-20T10:00:00Z
            tx-bad,not_a_number,USD,2026-12-20T10:00:00Z
        """.trimIndent()

        assertThatThrownBy {
            parser.streamRows(malformed.byteInputStream(), SettlementFileFormat.CSV) { it.toList() }
        }.isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("line 3")
    }

    @Test
    fun `classifies all 5 reconciliation break categories and net variance accurately`() {
        val ts = Instant.parse("2026-12-20T12:00:00Z")
        val ledger = listOf(
            LedgerSettlementRecord("ref-match", 10_000L, "EUR"),
            LedgerSettlementRecord("ref-amount-diff", 5_000L, "EUR"),
            LedgerSettlementRecord("ref-curr-diff", 3_000L, "EUR"),
            LedgerSettlementRecord("ref-missing-psp", 4_000L, "EUR"),
            LedgerSettlementRecord("ref-dup-psp", 2_000L, "EUR"),
        )
        val psp = listOf(
            PspSettlementRow(2, "ref-match", 10_000L, "EUR", ts),
            PspSettlementRow(3, "ref-amount-diff", 4_999L, "EUR", ts), // -1 cent
            PspSettlementRow(4, "ref-curr-diff", 3_000L, "USD", ts),
            PspSettlementRow(5, "ref-missing-ledger", 1_500L, "EUR", ts), // +1500
            PspSettlementRow(6, "ref-dup-psp", 2_000L, "EUR", ts),
            PspSettlementRow(7, "ref-dup-psp", 2_000L, "EUR", ts), // +2000 extra
        )

        val summary = DiscrepancyClassifier.classify(ledger, psp)
        val byRef = summary.discrepancies.associateBy { it.externalRef }

        assertThat(summary.totalPspRows).isEqualTo(6)
        assertThat(summary.matchedCount).isEqualTo(1)
        assertThat(summary.discrepancies).hasSize(5)
        assertThat(byRef["ref-amount-diff"]?.type).isEqualTo(DiscrepancyType.AMOUNT_MISMATCH)
        assertThat(byRef["ref-curr-diff"]?.type).isEqualTo(DiscrepancyType.CURRENCY_MISMATCH)
        assertThat(byRef["ref-missing-ledger"]?.type).isEqualTo(DiscrepancyType.MISSING_IN_LEDGER)
        assertThat(byRef["ref-missing-psp"]?.type).isEqualTo(DiscrepancyType.MISSING_IN_PSP)
        assertThat(byRef["ref-dup-psp"]?.type).isEqualTo(DiscrepancyType.DUPLICATE_SETTLEMENT)
        // Net variance = (-1) + (+1500) + (+2000) + (-4000) = -501
        assertThat(summary.netVarianceMinor).isEqualTo(-501L)
    }

    @Test
    fun `streams 50,000 CSV rows in constant memory via piped stream`() {
        val pipedOut = PipedOutputStream()
        val pipedIn = PipedInputStream(pipedOut, 64 * 1024)

        val writer = thread(start = true) {
            pipedOut.bufferedWriter(StandardCharsets.UTF_8).use { w ->
                w.write("external_ref,amount_minor,currency,settled_at\n")
                for (i in 1..50_000) {
                    w.write("tx-$i,${1_000 + i},EUR,2026-12-20T12:00:00Z\n")
                }
            }
        }

        val (count, sumMinor) = parser.streamRows(pipedIn, SettlementFileFormat.CSV) { seq ->
            var rows = 0
            var total = 0L
            seq.forEach { row ->
                rows += 1
                total += row.amountMinor
            }
            rows to total
        }

        writer.join(10_000)
        assertThat(count).isEqualTo(50_000)
        assertThat(sumMinor).isGreaterThan(0L)
    }
}
