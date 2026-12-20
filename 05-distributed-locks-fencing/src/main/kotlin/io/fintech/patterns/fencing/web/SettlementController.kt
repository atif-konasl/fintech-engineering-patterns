package io.fintech.patterns.fencing.web

import io.fintech.patterns.common.money.Money
import io.fintech.patterns.fencing.domain.SettlementBatchEntity
import io.fintech.patterns.fencing.domain.SettlementBatchStatus
import io.fintech.patterns.fencing.service.FencedSettlementService
import jakarta.validation.Valid
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.time.Instant
import java.util.UUID

data class CreateBatchRequest(
    @field:NotBlank
    val batchCode: String,
    @field:Size(min = 3, max = 3)
    val currency: String,
)

data class SettleBatchRequest(
    @field:Min(1)
    val amountMinor: Long,
    @field:Size(min = 3, max = 3)
    val currency: String,
    @field:NotBlank
    val workerId: String,
)

data class SettlementBatchResponse(
    val id: UUID,
    val batchCode: String,
    val status: SettlementBatchStatus,
    val settledAmountMinor: Long,
    val currency: String,
    val lastFencingToken: Long,
    val updatedBy: String?,
    val updatedAt: Instant,
) {
    companion object {
        fun from(entity: SettlementBatchEntity): SettlementBatchResponse = SettlementBatchResponse(
            id = entity.id,
            batchCode = entity.batchCode,
            status = entity.status,
            settledAmountMinor = entity.settledAmountMinor,
            currency = entity.currency,
            lastFencingToken = entity.lastFencingToken,
            updatedBy = entity.updatedBy,
            updatedAt = entity.updatedAt,
        )
    }
}

@RestController
@RequestMapping("/api/v1/settlement-batches")
class SettlementController(
    private val settlementService: FencedSettlementService,
) {
    @PostMapping
    fun createBatch(@Valid @RequestBody request: CreateBatchRequest): ResponseEntity<SettlementBatchResponse> {
        val batch = settlementService.createBatch(request.batchCode, request.currency)
        return ResponseEntity.status(HttpStatus.CREATED).body(SettlementBatchResponse.from(batch))
    }

    @GetMapping("/{id}")
    fun getBatch(@PathVariable id: UUID): SettlementBatchResponse =
        SettlementBatchResponse.from(settlementService.getBatch(id))

    @PostMapping("/{id}/settle")
    fun settleBatch(
        @PathVariable id: UUID,
        @Valid @RequestBody request: SettleBatchRequest,
    ): SettlementBatchResponse {
        val updated = settlementService.settleBatchUnderLock(
            batchId = id,
            settledAmount = Money.of(request.amountMinor, request.currency),
            workerId = request.workerId,
        )
        return SettlementBatchResponse.from(updated)
    }
}
