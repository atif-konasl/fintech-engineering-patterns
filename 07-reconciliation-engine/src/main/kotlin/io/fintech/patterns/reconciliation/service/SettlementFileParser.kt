package io.fintech.patterns.reconciliation.service

import com.fasterxml.jackson.databind.ObjectMapper
import io.fintech.patterns.reconciliation.domain.SettlementFileFormat
import org.springframework.stereotype.Component
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.time.Instant

data class PspSettlementRow(
    val lineNumber: Int,
    val externalRef: String,
    val amountMinor: Long,
    val currency: String,
    val settledAt: Instant,
)

private data class JsonlSettlementLine(
    val externalRef: String,
    val amountMinor: Long,
    val currency: String,
    val settledAt: Instant,
)

/**
 * Constant-memory streaming parser for PSP settlement CSV and JSONL files.
 *
 * Uses lazy Kotlin [Sequence] over [BufferedReader] so arbitrarily large settlement files
 * can be chunked directly into database staging tables without loading the file onto the JVM heap.
 */
@Component
class SettlementFileParser(
    private val objectMapper: ObjectMapper,
) {
    fun <T> streamRows(
        inputStream: InputStream,
        format: SettlementFileFormat,
        consumer: (Sequence<PspSettlementRow>) -> T,
    ): T = BufferedReader(InputStreamReader(inputStream, StandardCharsets.UTF_8)).use { reader ->
        val sequence = when (format) {
            SettlementFileFormat.CSV -> parseCsv(reader)
            SettlementFileFormat.JSONL -> parseJsonl(reader)
        }
        consumer(sequence)
    }

    private fun parseCsv(reader: BufferedReader): Sequence<PspSettlementRow> = sequence {
        var lineNumber = 0
        var headerConsumed = false
        val iterator = reader.lineSequence().iterator()
        while (iterator.hasNext()) {
            val rawLine = iterator.next()
            lineNumber += 1
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty()) continue

            if (!headerConsumed && trimmed.startsWith("external_ref", ignoreCase = true)) {
                headerConsumed = true
                continue
            }
            headerConsumed = true

            val parts = trimmed.split(',')
            require(parts.size == 4) {
                "Malformed CSV line $lineNumber: expected 4 columns (external_ref,amount_minor,currency,settled_at)"
            }
            val externalRef = parts[0].trim().also { require(it.isNotEmpty()) { "Blank external_ref at CSV line $lineNumber" } }
            val amountMinor = parts[1].trim().toLongOrNull()
                ?: throw IllegalArgumentException("Invalid amount_minor '${parts[1]}' at CSV line $lineNumber")
            val currency = parts[2].trim().uppercase().also {
                require(it.length == 3) { "Invalid ISO-4217 currency '$it' at CSV line $lineNumber" }
            }
            val settledAt = Instant.parse(parts[3].trim())

            yield(
                PspSettlementRow(
                    lineNumber = lineNumber,
                    externalRef = externalRef,
                    amountMinor = amountMinor,
                    currency = currency,
                    settledAt = settledAt,
                ),
            )
        }
    }

    private fun parseJsonl(reader: BufferedReader): Sequence<PspSettlementRow> = sequence {
        var lineNumber = 0
        val iterator = reader.lineSequence().iterator()
        while (iterator.hasNext()) {
            val rawLine = iterator.next()
            lineNumber += 1
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty()) continue

            val parsed = try {
                objectMapper.readValue(trimmed, JsonlSettlementLine::class.java)
            } catch (ex: Exception) {
                throw IllegalArgumentException("Malformed JSONL at line $lineNumber: ${ex.message}", ex)
            }

            require(parsed.externalRef.isNotBlank()) { "Blank externalRef at JSONL line $lineNumber" }
            val currency = parsed.currency.trim().uppercase()
            require(currency.length == 3) { "Invalid ISO-4217 currency '$currency' at JSONL line $lineNumber" }

            yield(
                PspSettlementRow(
                    lineNumber = lineNumber,
                    externalRef = parsed.externalRef.trim(),
                    amountMinor = parsed.amountMinor,
                    currency = currency,
                    settledAt = parsed.settledAt,
                ),
            )
        }
    }
}
