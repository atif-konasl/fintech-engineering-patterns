package io.fintech.patterns.reconciliation.service

import io.fintech.patterns.common.error.ResourceNotFoundException
import io.fintech.patterns.reconciliation.domain.DiscrepancyType
import io.fintech.patterns.reconciliation.domain.ReconciliationDiscrepancyEntity
import io.fintech.patterns.reconciliation.domain.ReconciliationRunEntity
import io.fintech.patterns.reconciliation.domain.SettlementFileFormat
import io.fintech.patterns.reconciliation.repository.ReconciliationDiscrepancyRepository
import io.fintech.patterns.reconciliation.repository.ReconciliationRunRepository
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.io.InputStream
import java.nio.file.Files
import java.security.DigestInputStream
import java.security.MessageDigest
import java.sql.Timestamp
import java.time.Clock
import java.time.LocalDate
import java.util.UUID

data class ReconciliationReport(
    val run: ReconciliationRunEntity,
    val discrepancies: List<ReconciliationDiscrepancyEntity>,
    val replayedExistingRun: Boolean,
)

/**
 * Production streaming reconciliation engine:
 * 1. Copies incoming settlement stream to a temp file using an 8KB buffer while computing SHA-256
 *    (O(1) JVM heap memory regardless of file size).
 * 2. Checks `reconciliation_runs.file_checksum` for idempotent re-upload handling.
 * 3. Streams parsed CSV/JSONL rows in 1,000-row chunks into `psp_settlement_staging` via JDBC `batchUpdate`.
 * 4. Executes set-based PostgreSQL JOIN / GROUP BY queries to classify all 5 break categories.
 * 5. Persists discrepancies + run summary and cleans up staging rows atomically.
 */
@Service
class ReconciliationEngineService(
    private val fileParser: SettlementFileParser,
    private val runRepository: ReconciliationRunRepository,
    private val discrepancyRepository: ReconciliationDiscrepancyRepository,
    private val jdbcTemplate: JdbcTemplate,
    private val clock: Clock,
) {
    @Transactional
    fun reconcile(
        pspName: String,
        settlementDate: LocalDate,
        format: SettlementFileFormat,
        inputStream: InputStream,
    ): ReconciliationReport {
        require(pspName.isNotBlank()) { "pspName must not be blank" }

        val tempFile = Files.createTempFile("psp-settlement-", ".tmp")
        try {
            val fileChecksum = copyAndHash(inputStream, tempFile)

            // Idempotent re-upload guard: identical settlement file returns the existing completed report
            val existingRun = runRepository.findByFileChecksum(fileChecksum)
            if (existingRun != null) {
                val existingBreaks = discrepancyRepository.findAllByRunIdOrderByCreatedAtAscExternalRefAsc(existingRun.id)
                return ReconciliationReport(
                    run = existingRun,
                    discrepancies = existingBreaks,
                    replayedExistingRun = true,
                )
            }

            val startedAt = clock.instant()
            val run = runRepository.saveAndFlush(
                ReconciliationRunEntity(
                    pspName = pspName.uppercase(),
                    settlementDate = settlementDate,
                    fileChecksum = fileChecksum,
                    format = format,
                    startedAt = startedAt,
                ),
            )

            val totalPspRows = Files.newInputStream(tempFile).use { fileStream ->
                fileParser.streamRows(fileStream, format) { rowSequence ->
                    stageRowsInBatches(run.id, rowSequence)
                }
            }

            val detected = detectDiscrepanciesInSql(run.id, run.pspName, settlementDate)
            val matchedCount = countExactMatchesInSql(run.id, run.pspName, settlementDate)
            val netVariance = computeNetVariance(detected)

            val now = clock.instant()
            val savedDiscrepancies = discrepancyRepository.saveAllAndFlush(
                detected.map { d ->
                    ReconciliationDiscrepancyEntity(
                        runId = run.id,
                        externalRef = d.externalRef,
                        discrepancyType = d.type,
                        ledgerAmountMinor = d.ledgerAmountMinor,
                        pspAmountMinor = d.pspAmountMinor,
                        ledgerCurrency = d.ledgerCurrency,
                        pspCurrency = d.pspCurrency,
                        details = d.details.take(500),
                        createdAt = now,
                    )
                },
            )

            run.markCompleted(
                totalPspRows = totalPspRows,
                matchedCount = matchedCount,
                discrepancyCount = savedDiscrepancies.size,
                netVarianceMinor = netVariance,
                completedAt = now,
            )
            val completedRun = runRepository.saveAndFlush(run)

            // Purge staging rows for this run once discrepancies and summary are committed
            jdbcTemplate.update("DELETE FROM psp_settlement_staging WHERE run_id = ?", run.id)

            return ReconciliationReport(
                run = completedRun,
                discrepancies = savedDiscrepancies,
                replayedExistingRun = false,
            )
        } finally {
            Files.deleteIfExists(tempFile)
        }
    }

    @Transactional(readOnly = true)
    fun getReport(runId: UUID): ReconciliationReport {
        val run = runRepository.findById(runId)
            .orElseThrow { ResourceNotFoundException("Reconciliation run $runId not found") }
        val discrepancies = discrepancyRepository.findAllByRunIdOrderByCreatedAtAscExternalRefAsc(run.id)
        return ReconciliationReport(run = run, discrepancies = discrepancies, replayedExistingRun = false)
    }

    @Transactional
    fun resolveDiscrepancy(discrepancyId: UUID): ReconciliationDiscrepancyEntity {
        val discrepancy = discrepancyRepository.findById(discrepancyId)
            .orElseThrow { ResourceNotFoundException("Discrepancy $discrepancyId not found") }
        discrepancy.resolved = true
        return discrepancyRepository.saveAndFlush(discrepancy)
    }

    private fun copyAndHash(inputStream: InputStream, target: java.nio.file.Path): String {
        val digest = MessageDigest.getInstance("SHA-256")
        DigestInputStream(inputStream, digest).use { dis ->
            Files.newOutputStream(target).use { out ->
                dis.copyTo(out, bufferSize = 8 * 1024)
            }
        }
        return digest.digest().joinToString(separator = "") { "%02x".format(it) }
    }

    private fun stageRowsInBatches(runId: UUID, rows: Sequence<PspSettlementRow>): Int {
        var total = 0
        val insertSql = """
            INSERT INTO psp_settlement_staging (id, run_id, line_number, external_ref, amount_minor, currency, settled_at)
            VALUES (?, ?, ?, ?, ?, ?, ?)
        """.trimIndent()

        rows.chunked(BATCH_SIZE).forEach { chunk ->
            jdbcTemplate.batchUpdate(insertSql, chunk, chunk.size) { ps, row ->
                ps.setObject(1, UUID.randomUUID())
                ps.setObject(2, runId)
                ps.setInt(3, row.lineNumber)
                ps.setString(4, row.externalRef)
                ps.setLong(5, row.amountMinor)
                ps.setString(6, row.currency)
                ps.setTimestamp(7, Timestamp.from(row.settledAt))
            }
            total += chunk.size
        }
        return total
    }

    private fun detectDiscrepanciesInSql(
        runId: UUID,
        pspName: String,
        settlementDate: LocalDate,
    ): List<ClassifiedDiscrepancy> {
        val results = mutableListOf<ClassifiedDiscrepancy>()

        // 1. DUPLICATE_SETTLEMENT
        jdbcTemplate.query(
            """
            SELECT s.external_ref,
                   COUNT(*) AS occurrences,
                   SUM(s.amount_minor) AS total_psp_amount,
                   MIN(s.currency) AS psp_currency,
                   l.amount_minor AS ledger_amount,
                   l.currency AS ledger_currency
            FROM psp_settlement_staging s
            LEFT JOIN internal_ledger_settlements l
              ON l.external_ref = s.external_ref
             AND l.psp_name = ?
             AND l.settlement_date = ?
            WHERE s.run_id = ?
            GROUP BY s.external_ref, l.amount_minor, l.currency
            HAVING COUNT(*) > 1
            """.trimIndent(),
            { rs, _ ->
                val ref = rs.getString("external_ref")
                val occurrences = rs.getInt("occurrences")
                val totalPsp = rs.getLong("total_psp_amount")
                val pspCurr = rs.getString("psp_currency")
                val ledgerAmt = rs.getObject("ledger_amount")?.let { (it as Number).toLong() }
                val ledgerCurr = rs.getString("ledger_currency")
                results.add(
                    ClassifiedDiscrepancy(
                        externalRef = ref,
                        type = DiscrepancyType.DUPLICATE_SETTLEMENT,
                        ledgerAmountMinor = ledgerAmt,
                        pspAmountMinor = totalPsp,
                        ledgerCurrency = ledgerCurr,
                        pspCurrency = pspCurr,
                        details = "Duplicate PSP settlement: appeared $occurrences times totaling $totalPsp $pspCurr",
                    ),
                )
            },
            pspName,
            settlementDate,
            runId,
        )

        // 2. MISSING_IN_LEDGER (non-duplicate PSP rows absent from internal ledger)
        jdbcTemplate.query(
            """
            WITH unique_psp AS (
                SELECT external_ref, MIN(amount_minor) AS amount_minor, MIN(currency) AS currency
                FROM psp_settlement_staging
                WHERE run_id = ?
                GROUP BY external_ref
                HAVING COUNT(*) = 1
            )
            SELECT p.external_ref, p.amount_minor, p.currency
            FROM unique_psp p
            LEFT JOIN internal_ledger_settlements l
              ON l.external_ref = p.external_ref
             AND l.psp_name = ?
             AND l.settlement_date = ?
            WHERE l.id IS NULL
            """.trimIndent(),
            { rs, _ ->
                val ref = rs.getString("external_ref")
                val amt = rs.getLong("amount_minor")
                val curr = rs.getString("currency")
                results.add(
                    ClassifiedDiscrepancy(
                        externalRef = ref,
                        type = DiscrepancyType.MISSING_IN_LEDGER,
                        pspAmountMinor = amt,
                        pspCurrency = curr,
                        details = "Settled by PSP for $amt $curr but missing in internal ledger",
                    ),
                )
            },
            runId,
            pspName,
            settlementDate,
        )

        // 3. CURRENCY_MISMATCH
        jdbcTemplate.query(
            """
            WITH unique_psp AS (
                SELECT external_ref, MIN(amount_minor) AS amount_minor, MIN(currency) AS currency
                FROM psp_settlement_staging
                WHERE run_id = ?
                GROUP BY external_ref
                HAVING COUNT(*) = 1
            )
            SELECT p.external_ref, l.amount_minor AS ledger_amount, p.amount_minor AS psp_amount,
                   l.currency AS ledger_currency, p.currency AS psp_currency
            FROM unique_psp p
            INNER JOIN internal_ledger_settlements l
              ON l.external_ref = p.external_ref
             AND l.psp_name = ?
             AND l.settlement_date = ?
            WHERE p.currency <> l.currency
            """.trimIndent(),
            { rs, _ ->
                val ref = rs.getString("external_ref")
                val ledgerAmt = rs.getLong("ledger_amount")
                val pspAmt = rs.getLong("psp_amount")
                val ledgerCurr = rs.getString("ledger_currency")
                val pspCurr = rs.getString("psp_currency")
                results.add(
                    ClassifiedDiscrepancy(
                        externalRef = ref,
                        type = DiscrepancyType.CURRENCY_MISMATCH,
                        ledgerAmountMinor = ledgerAmt,
                        pspAmountMinor = pspAmt,
                        ledgerCurrency = ledgerCurr,
                        pspCurrency = pspCurr,
                        details = "Currency mismatch: ledger=$ledgerCurr, psp=$pspCurr",
                    ),
                )
            },
            runId,
            pspName,
            settlementDate,
        )

        // 4. AMOUNT_MISMATCH
        jdbcTemplate.query(
            """
            WITH unique_psp AS (
                SELECT external_ref, MIN(amount_minor) AS amount_minor, MIN(currency) AS currency
                FROM psp_settlement_staging
                WHERE run_id = ?
                GROUP BY external_ref
                HAVING COUNT(*) = 1
            )
            SELECT p.external_ref, l.amount_minor AS ledger_amount, p.amount_minor AS psp_amount,
                   l.currency AS currency
            FROM unique_psp p
            INNER JOIN internal_ledger_settlements l
              ON l.external_ref = p.external_ref
             AND l.psp_name = ?
             AND l.settlement_date = ?
            WHERE p.currency = l.currency
              AND p.amount_minor <> l.amount_minor
            """.trimIndent(),
            { rs, _ ->
                val ref = rs.getString("external_ref")
                val ledgerAmt = rs.getLong("ledger_amount")
                val pspAmt = rs.getLong("psp_amount")
                val curr = rs.getString("currency")
                val diff = pspAmt - ledgerAmt
                results.add(
                    ClassifiedDiscrepancy(
                        externalRef = ref,
                        type = DiscrepancyType.AMOUNT_MISMATCH,
                        ledgerAmountMinor = ledgerAmt,
                        pspAmountMinor = pspAmt,
                        ledgerCurrency = curr,
                        pspCurrency = curr,
                        details = "Amount mismatch ($curr): ledger=$ledgerAmt, psp=$pspAmt (diff=$diff)",
                    ),
                )
            },
            runId,
            pspName,
            settlementDate,
        )

        // 5. MISSING_IN_PSP
        jdbcTemplate.query(
            """
            SELECT l.external_ref, l.amount_minor, l.currency
            FROM internal_ledger_settlements l
            WHERE l.psp_name = ?
              AND l.settlement_date = ?
              AND NOT EXISTS (
                  SELECT 1 FROM psp_settlement_staging s
                  WHERE s.run_id = ?
                    AND s.external_ref = l.external_ref
              )
            """.trimIndent(),
            { rs, _ ->
                val ref = rs.getString("external_ref")
                val amt = rs.getLong("amount_minor")
                val curr = rs.getString("currency")
                results.add(
                    ClassifiedDiscrepancy(
                        externalRef = ref,
                        type = DiscrepancyType.MISSING_IN_PSP,
                        ledgerAmountMinor = amt,
                        ledgerCurrency = curr,
                        details = "Recorded in internal ledger for $amt $curr but absent from PSP file",
                    ),
                )
            },
            pspName,
            settlementDate,
            runId,
        )

        return results
    }

    private fun countExactMatchesInSql(runId: UUID, pspName: String, settlementDate: LocalDate): Int =
        jdbcTemplate.queryForObject(
            """
            WITH unique_psp AS (
                SELECT external_ref, MIN(amount_minor) AS amount_minor, MIN(currency) AS currency
                FROM psp_settlement_staging
                WHERE run_id = ?
                GROUP BY external_ref
                HAVING COUNT(*) = 1
            )
            SELECT COUNT(*)
            FROM unique_psp p
            INNER JOIN internal_ledger_settlements l
              ON l.external_ref = p.external_ref
             AND l.psp_name = ?
             AND l.settlement_date = ?
            WHERE p.currency = l.currency
              AND p.amount_minor = l.amount_minor
            """.trimIndent(),
            Int::class.java,
            runId,
            pspName,
            settlementDate,
        ) ?: 0

    private fun computeNetVariance(discrepancies: List<ClassifiedDiscrepancy>): Long =
        discrepancies.fold(0L) { acc, d ->
            when (d.type) {
                DiscrepancyType.MISSING_IN_LEDGER -> acc + (d.pspAmountMinor ?: 0L)
                DiscrepancyType.MISSING_IN_PSP -> acc - (d.ledgerAmountMinor ?: 0L)
                DiscrepancyType.AMOUNT_MISMATCH -> acc + ((d.pspAmountMinor ?: 0L) - (d.ledgerAmountMinor ?: 0L))
                DiscrepancyType.DUPLICATE_SETTLEMENT ->
                    if (d.ledgerCurrency == null || d.ledgerCurrency == d.pspCurrency) {
                        acc + ((d.pspAmountMinor ?: 0L) - (d.ledgerAmountMinor ?: 0L))
                    } else {
                        acc
                    }
                DiscrepancyType.CURRENCY_MISMATCH -> acc
            }
        }

    companion object {
        private const val BATCH_SIZE = 1_000
    }
}
