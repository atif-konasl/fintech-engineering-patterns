package io.fintech.patterns.locking.web

import io.fintech.patterns.common.error.PreconditionFailedException
import io.fintech.patterns.common.error.PreconditionRequiredException
import io.fintech.patterns.common.error.ResourceNotFoundException
import io.fintech.patterns.locking.domain.AccountEntity
import io.fintech.patterns.locking.repository.AccountRepository
import io.fintech.patterns.locking.service.OptimisticAccountService
import jakarta.validation.Valid
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.time.Clock
import java.util.UUID

data class CreateAccountRequest(
    @field:NotBlank
    val ownerId: String,
    @field:Min(0)
    val initialBalanceMinor: Long,
    @field:Size(min = 3, max = 3)
    val currency: String,
)

data class UpdateDailyLimitRequest(
    @field:Min(0)
    val dailyLimitMinor: Long,
)

data class AccountResponse(
    val id: UUID,
    val ownerId: String,
    val balanceMinor: Long,
    val dailyLimitMinor: Long,
    val currency: String,
    val version: Long,
) {
    companion object {
        fun from(entity: AccountEntity): AccountResponse = AccountResponse(
            id = entity.id,
            ownerId = entity.ownerId,
            balanceMinor = entity.balanceMinor,
            dailyLimitMinor = entity.dailyLimitMinor,
            currency = entity.currency,
            version = entity.version,
        )
    }
}

@RestController
@RequestMapping("/api/v1/accounts")
class AccountController(
    private val accountRepository: AccountRepository,
    private val optimisticAccountService: OptimisticAccountService,
    private val clock: Clock,
) {
    @PostMapping
    fun createAccount(@Valid @RequestBody request: CreateAccountRequest): ResponseEntity<AccountResponse> {
        val saved = accountRepository.saveAndFlush(
            AccountEntity(
                ownerId = request.ownerId,
                balanceMinor = request.initialBalanceMinor,
                currency = request.currency.uppercase(),
                createdAt = clock.instant(),
            ),
        )
        return ResponseEntity.status(HttpStatus.CREATED)
            .eTag(saved.version.toString())
            .body(AccountResponse.from(saved))
    }

    @GetMapping("/{id}")
    fun getAccount(@PathVariable id: UUID): ResponseEntity<AccountResponse> {
        val account = accountRepository.findById(id)
            .orElseThrow { ResourceNotFoundException("Account $id not found") }
        return ResponseEntity.ok()
            .eTag(account.version.toString())
            .body(AccountResponse.from(account))
    }

    @PatchMapping("/{id}/daily-limit")
    fun updateDailyLimit(
        @PathVariable id: UUID,
        @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) ifMatch: String?,
        @Valid @RequestBody request: UpdateDailyLimitRequest,
    ): ResponseEntity<AccountResponse> {
        if (ifMatch.isNullOrBlank()) {
            throw PreconditionRequiredException("If-Match header with current ETag is required to update daily limit")
        }

        val expectedVersion = parseETagVersion(ifMatch)
        val updated = optimisticAccountService.updateDailyLimitWithExpectedVersion(
            accountId = id,
            expectedVersion = expectedVersion,
            newDailyLimitMinor = request.dailyLimitMinor,
        )

        return ResponseEntity.ok()
            .eTag(updated.version.toString())
            .body(AccountResponse.from(updated))
    }

    private fun parseETagVersion(rawHeader: String): Long {
        val normalized = rawHeader.trim()
            .removePrefix("W/")
            .removePrefix("\"")
            .removeSuffix("\"")
        return normalized.toLongOrNull()
            ?: throw PreconditionFailedException("Invalid If-Match ETag header: $rawHeader")
    }
}
