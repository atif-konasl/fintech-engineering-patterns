package io.fintech.patterns.reconciliation.service

import io.fintech.patterns.reconciliation.domain.DiscrepancyType

data class LedgerSettlementRecord(
    val externalRef: String,
    val amountMinor: Long,
    val currency: String,
)

data class ClassifiedDiscrepancy(
    val externalRef: String,
    val type: DiscrepancyType,
    val ledgerAmountMinor: Long? = null,
    val pspAmountMinor: Long? = null,
    val ledgerCurrency: String? = null,
    val pspCurrency: String? = null,
    val details: String,
)

data class ClassificationSummary(
    val totalPspRows: Int,
    val matchedCount: Int,
    val discrepancies: List<ClassifiedDiscrepancy>,
    val netVarianceMinor: Long,
)

/**
 * Pure reference discrepancy classifier implementing all 5 FinTech reconciliation break rules.
 *
 * Mirrors the exact SQL semantics used by [ReconciliationEngineService] on large staged files
 * while enabling fast unit testing of every classification edge case.
 */
object DiscrepancyClassifier {

    fun classify(
        ledgerRows: Collection<LedgerSettlementRecord>,
        pspRows: Collection<PspSettlementRow>,
    ): ClassificationSummary {
        val ledgerByRef = ledgerRows.associateBy { it.externalRef }
        val pspByRef = pspRows.groupBy { it.externalRef }

        var matchedCount = 0
        var netVariance = 0L
        val discrepancies = mutableListOf<ClassifiedDiscrepancy>()

        for ((ref, rows) in pspByRef) {
            val ledger = ledgerByRef[ref]
            if (rows.size > 1) {
                val totalPsp = rows.sumOf { it.amountMinor }
                val pspCurrency = rows.first().currency
                discrepancies.add(
                    ClassifiedDiscrepancy(
                        externalRef = ref,
                        type = DiscrepancyType.DUPLICATE_SETTLEMENT,
                        ledgerAmountMinor = ledger?.amountMinor,
                        pspAmountMinor = totalPsp,
                        ledgerCurrency = ledger?.currency,
                        pspCurrency = pspCurrency,
                        details = "Duplicate PSP settlement: appeared ${rows.size} times totaling $totalPsp $pspCurrency",
                    ),
                )
                if (ledger == null || ledger.currency == pspCurrency) {
                    netVariance += totalPsp - (ledger?.amountMinor ?: 0L)
                }
                continue
            }

            val psp = rows.single()
            if (ledger == null) {
                discrepancies.add(
                    ClassifiedDiscrepancy(
                        externalRef = ref,
                        type = DiscrepancyType.MISSING_IN_LEDGER,
                        pspAmountMinor = psp.amountMinor,
                        pspCurrency = psp.currency,
                        details = "Settled by PSP for ${psp.amountMinor} ${psp.currency} but missing in internal ledger",
                    ),
                )
                netVariance += psp.amountMinor
            } else if (ledger.currency != psp.currency) {
                discrepancies.add(
                    ClassifiedDiscrepancy(
                        externalRef = ref,
                        type = DiscrepancyType.CURRENCY_MISMATCH,
                        ledgerAmountMinor = ledger.amountMinor,
                        pspAmountMinor = psp.amountMinor,
                        ledgerCurrency = ledger.currency,
                        pspCurrency = psp.currency,
                        details = "Currency mismatch: ledger=${ledger.currency}, psp=${psp.currency}",
                    ),
                )
            } else if (ledger.amountMinor != psp.amountMinor) {
                val delta = psp.amountMinor - ledger.amountMinor
                discrepancies.add(
                    ClassifiedDiscrepancy(
                        externalRef = ref,
                        type = DiscrepancyType.AMOUNT_MISMATCH,
                        ledgerAmountMinor = ledger.amountMinor,
                        pspAmountMinor = psp.amountMinor,
                        ledgerCurrency = ledger.currency,
                        pspCurrency = psp.currency,
                        details = "Amount mismatch (${psp.currency}): ledger=${ledger.amountMinor}, psp=${psp.amountMinor} (diff=$delta)",
                    ),
                )
                netVariance += delta
            } else {
                matchedCount += 1
            }
        }

        for ((ref, ledger) in ledgerByRef) {
            if (ref !in pspByRef) {
                discrepancies.add(
                    ClassifiedDiscrepancy(
                        externalRef = ref,
                        type = DiscrepancyType.MISSING_IN_PSP,
                        ledgerAmountMinor = ledger.amountMinor,
                        ledgerCurrency = ledger.currency,
                        details = "Recorded in internal ledger for ${ledger.amountMinor} ${ledger.currency} but absent from PSP file",
                    ),
                )
                netVariance -= ledger.amountMinor
            }
        }

        return ClassificationSummary(
            totalPspRows = pspRows.size,
            matchedCount = matchedCount,
            discrepancies = discrepancies,
            netVarianceMinor = netVariance,
        )
    }
}
