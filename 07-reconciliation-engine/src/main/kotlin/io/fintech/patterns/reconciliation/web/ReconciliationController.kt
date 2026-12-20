package io.fintech.patterns.reconciliation.web

import io.fintech.patterns.reconciliation.domain.DiscrepancyType
import io.fintech.patterns.reconciliation.domain.ReconciliationDiscrepancyEntity
import io.fintech.patterns.reconciliation.domain.ReconciliationRunStatus
import io.fintech.patterns.reconciliation.domain.SettlementFileFormat
import io.fintech.patterns.reconciliation.service.ReconciliationEngineService
import io.fintech.patterns.reconciliation.service.ReconciliationReport
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

data class DiscrepancyResponse(
    val id: UUID,
    val externalRef: String,
    val type: DiscrepancyType,
    val ledgerAmountMinor: Long?,
    val pspAmountMinor: Long?,
    val ledgerCurrency: String?,
    val pspCurrency: String?,
    val details: String,
    val resolved: Boolean,
) {
    companion object {
        fun from(entity: ReconciliationDiscrepancyEntity): DiscrepancyResponse = DiscrepancyResponse(
            id = entity.id,
            externalRef = entity.externalRef,
            type = entity.discrepancyType,
            ledgerAmountMinor = entity.ledgerAmountMinor,
            pspAmountMinor = entity.pspAmountMinor,
            ledgerCurrency = entity.ledgerCurrency,
            pspCurrency = entity.pspCurrency,
            details = entity.details,
            resolved = entity.resolved,
        )
    }
}

data class ReconciliationReportResponse(
    val runId: UUID,
    val pspName: String,
    val settlementDate: LocalDate,
    val fileChecksum: String,
    val format: SettlementFileFormat,
    val status: ReconciliationRunStatus,
    val totalPspRows: Int,
    val matchedCount: Int,
    val discrepancyCount: Int,
    val netVarianceMinor: Long,
    val replayedExistingRun: Boolean,
    val completedAt: Instant?,
    val discrepancies: List<DiscrepancyResponse>,
) {
    companion object {
        fun from(report: ReconciliationReport): ReconciliationReportResponse = ReconciliationReportResponse(
            runId = report.run.id,
            pspName = report.run.pspName,
            settlementDate = report.run.settlementDate,
            fileChecksum = report.run.fileChecksum,
            format = report.run.format,
            status = report.run.status,
            totalPspRows = report.run.totalPspRows,
            matchedCount = report.run.matchedCount,
            discrepancyCount = report.run.discrepancyCount,
            netVarianceMinor = report.run.netVarianceMinor,
            replayedExistingRun = report.replayedExistingRun,
            completedAt = report.run.completedAt,
            discrepancies = report.discrepancies.map(DiscrepancyResponse::from),
        )
    }
}

@RestController
@RequestMapping("/api/v1/reconciliation")
class ReconciliationController(
    private val engineService: ReconciliationEngineService,
) {
    @PostMapping("/runs")
    fun uploadSettlementFile(
        @RequestParam pspName: String,
        @RequestParam settlementDate: LocalDate,
        @RequestParam(defaultValue = "CSV") format: SettlementFileFormat,
        request: HttpServletRequest,
    ): ResponseEntity<ReconciliationReportResponse> {
        val report = engineService.reconcile(
            pspName = pspName,
            settlementDate = settlementDate,
            format = format,
            inputStream = request.inputStream,
        )
        val status = if (report.replayedExistingRun) HttpStatus.OK else HttpStatus.CREATED
        return ResponseEntity.status(status).body(ReconciliationReportResponse.from(report))
    }

    @GetMapping("/runs/{runId}")
    fun getReport(@PathVariable runId: UUID): ReconciliationReportResponse =
        ReconciliationReportResponse.from(engineService.getReport(runId))

    @PostMapping("/discrepancies/{discrepancyId}/resolve")
    fun resolveDiscrepancy(@PathVariable discrepancyId: UUID): DiscrepancyResponse =
        DiscrepancyResponse.from(engineService.resolveDiscrepancy(discrepancyId))
}
