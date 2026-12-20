package io.fintech.patterns.reconciliation

import io.fintech.patterns.common.test.PostgresTestContainerConfig
import io.fintech.patterns.reconciliation.domain.DiscrepancyType
import io.fintech.patterns.reconciliation.domain.InternalLedgerSettlementEntity
import io.fintech.patterns.reconciliation.domain.ReconciliationRunStatus
import io.fintech.patterns.reconciliation.domain.SettlementFileFormat
import io.fintech.patterns.reconciliation.repository.InternalLedgerSettlementRepository
import io.fintech.patterns.reconciliation.repository.ReconciliationDiscrepancyRepository
import io.fintech.patterns.reconciliation.repository.ReconciliationRunRepository
import io.fintech.patterns.reconciliation.service.ReconciliationEngineService
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.JdbcTemplate
import java.time.Clock
import java.time.LocalDate

@SpringBootTest
@Import(PostgresTestContainerConfig::class)
class ReconciliationEngineIntegrationTest {

    @Autowired
    private lateinit var engineService: ReconciliationEngineService

    @Autowired
    private lateinit var ledgerRepository: InternalLedgerSettlementRepository

    @Autowired
    private lateinit var runRepository: ReconciliationRunRepository

    @Autowired
    private lateinit var discrepancyRepository: ReconciliationDiscrepancyRepository

    @Autowired
    private lateinit var jdbcTemplate: JdbcTemplate

    @Autowired
    private lateinit var clock: Clock

    private val settlementDate = LocalDate.of(2026, 12, 20)

    @BeforeEach
    fun cleanUp() {
        discrepancyRepository.deleteAllInBatch()
        runRepository.deleteAllInBatch()
        ledgerRepository.deleteAllInBatch()
    }

    @Test
    fun `reconciles CSV settlement file detecting all 5 discrepancy types and exact matches`() {
        val now = clock.instant()
        ledgerRepository.saveAllAndFlush(
            listOf(
                InternalLedgerSettlementEntity(externalRef = "ref-ok-1", pspName = "ADYEN", amountMinor = 10_000L, currency = "EUR", settlementDate = settlementDate, createdAt = now),
                InternalLedgerSettlementEntity(externalRef = "ref-ok-2", pspName = "ADYEN", amountMinor = 25_000L, currency = "EUR", settlementDate = settlementDate, createdAt = now),
                InternalLedgerSettlementEntity(externalRef = "ref-amt-break", pspName = "ADYEN", amountMinor = 5_000L, currency = "EUR", settlementDate = settlementDate, createdAt = now),
                InternalLedgerSettlementEntity(externalRef = "ref-curr-break", pspName = "ADYEN", amountMinor = 3_000L, currency = "EUR", settlementDate = settlementDate, createdAt = now),
                InternalLedgerSettlementEntity(externalRef = "ref-missing-psp", pspName = "ADYEN", amountMinor = 4_000L, currency = "EUR", settlementDate = settlementDate, createdAt = now),
                InternalLedgerSettlementEntity(externalRef = "ref-dup", pspName = "ADYEN", amountMinor = 2_000L, currency = "EUR", settlementDate = settlementDate, createdAt = now),
            ),
        )

        val csv = """
            external_ref,amount_minor,currency,settled_at
            ref-ok-1,10000,EUR,2026-12-20T10:00:00Z
            ref-ok-2,25000,EUR,2026-12-20T10:01:00Z
            ref-amt-break,4999,EUR,2026-12-20T10:02:00Z
            ref-curr-break,3000,USD,2026-12-20T10:03:00Z
            ref-missing-ledger,1500,EUR,2026-12-20T10:04:00Z
            ref-dup,2000,EUR,2026-12-20T10:05:00Z
            ref-dup,2000,EUR,2026-12-20T10:06:00Z
        """.trimIndent()

        val report = engineService.reconcile(
            pspName = "ADYEN",
            settlementDate = settlementDate,
            format = SettlementFileFormat.CSV,
            inputStream = csv.byteInputStream(),
        )

        val breaksByRef = report.discrepancies.associateBy { it.externalRef }

        assertThat(report.replayedExistingRun).isFalse()
        assertThat(report.run.status).isEqualTo(ReconciliationRunStatus.COMPLETED)
        assertThat(report.run.totalPspRows).isEqualTo(7)
        assertThat(report.run.matchedCount).isEqualTo(2)
        assertThat(report.run.discrepancyCount).isEqualTo(5)
        assertThat(report.run.netVarianceMinor).isEqualTo(-501L)

        assertThat(breaksByRef["ref-amt-break"]?.discrepancyType).isEqualTo(DiscrepancyType.AMOUNT_MISMATCH)
        assertThat(breaksByRef["ref-curr-break"]?.discrepancyType).isEqualTo(DiscrepancyType.CURRENCY_MISMATCH)
        assertThat(breaksByRef["ref-missing-ledger"]?.discrepancyType).isEqualTo(DiscrepancyType.MISSING_IN_LEDGER)
        assertThat(breaksByRef["ref-missing-psp"]?.discrepancyType).isEqualTo(DiscrepancyType.MISSING_IN_PSP)
        assertThat(breaksByRef["ref-dup"]?.discrepancyType).isEqualTo(DiscrepancyType.DUPLICATE_SETTLEMENT)

        // Verify staging table was cleaned up after completion
        val remainingStaging = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM psp_settlement_staging WHERE run_id = ?",
            Int::class.java,
            report.run.id,
        )
        assertThat(remainingStaging).isZero()
    }

    @Test
    fun `reconciles JSONL file and replays idempotently when uploaded twice`() {
        val now = clock.instant()
        ledgerRepository.saveAndFlush(
            InternalLedgerSettlementEntity(
                externalRef = "stripe-1",
                pspName = "STRIPE",
                amountMinor = 8_000L,
                currency = "USD",
                settlementDate = settlementDate,
                createdAt = now,
            ),
        )

        val jsonl = """
            {"externalRef":"stripe-1","amountMinor":8000,"currency":"USD","settledAt":"2026-12-20T12:00:00Z"}
            {"externalRef":"stripe-unmatched","amountMinor":500,"currency":"USD","settledAt":"2026-12-20T12:01:00Z"}
        """.trimIndent()

        val first = engineService.reconcile("STRIPE", settlementDate, SettlementFileFormat.JSONL, jsonl.byteInputStream())
        val second = engineService.reconcile("STRIPE", settlementDate, SettlementFileFormat.JSONL, jsonl.byteInputStream())

        assertThat(first.replayedExistingRun).isFalse()
        assertThat(second.replayedExistingRun).isTrue()
        assertThat(second.run.id).isEqualTo(first.run.id)
        assertThat(runRepository.count()).isEqualTo(1)
        assertThat(discrepancyRepository.count()).isEqualTo(1)

        // Resolve the break for FinOps audit
        val resolved = engineService.resolveDiscrepancy(first.discrepancies.single().id)
        assertThat(resolved.resolved).isTrue()
    }

    @Test
    fun `streams and reconciles 5,000-row settlement batch efficiently`() {
        val now = clock.instant()
        val ledgerRows = (1..5_000).map { i ->
            InternalLedgerSettlementEntity(
                externalRef = "bulk-$i",
                pspName = "CHECKOUT",
                amountMinor = 1_000L + i,
                currency = "EUR",
                settlementDate = settlementDate,
                createdAt = now,
            )
        }
        ledgerRepository.saveAllAndFlush(ledgerRows)

        val csvBuilder = StringBuilder("external_ref,amount_minor,currency,settled_at\n")
        for (i in 1..5_000) {
            val amount = if (i == 2_500) 1_000L + i + 1L else 1_000L + i // Inject 1-cent break on row 2500
            csvBuilder.append("bulk-$i,$amount,EUR,2026-12-20T12:00:00Z\n")
        }

        val report = engineService.reconcile(
            pspName = "CHECKOUT",
            settlementDate = settlementDate,
            format = SettlementFileFormat.CSV,
            inputStream = csvBuilder.toString().byteInputStream(),
        )

        assertThat(report.run.totalPspRows).isEqualTo(5_000)
        assertThat(report.run.matchedCount).isEqualTo(4_999)
        assertThat(report.run.discrepancyCount).isEqualTo(1)
        assertThat(report.run.netVarianceMinor).isEqualTo(1L)
        assertThat(report.discrepancies.single().externalRef).isEqualTo("bulk-2500")
    }
}
