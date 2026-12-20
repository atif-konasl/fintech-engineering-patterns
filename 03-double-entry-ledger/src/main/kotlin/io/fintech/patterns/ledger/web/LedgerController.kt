package io.fintech.patterns.ledger.web

import io.fintech.patterns.common.money.Money
import io.fintech.patterns.ledger.domain.AccountType
import io.fintech.patterns.ledger.domain.PostingDirection
import io.fintech.patterns.ledger.service.AccountBalance
import io.fintech.patterns.ledger.service.LedgerService
import io.fintech.patterns.ledger.service.PostingLeg
import io.fintech.patterns.ledger.service.TrialBalance
import jakarta.validation.Valid
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.NotEmpty
import jakarta.validation.constraints.Size
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.time.Instant
import java.util.UUID

data class CreateLedgerAccountRequest(
    @field:NotBlank
    val code: String,
    @field:NotBlank
    val name: String,
    val accountType: AccountType,
    @field:Size(min = 3, max = 3)
    val currency: String,
)

data class LedgerAccountResponse(
    val id: UUID,
    val code: String,
    val name: String,
    val accountType: AccountType,
    val currency: String,
    val createdAt: Instant,
)

data class PostingLegRequest(
    val accountId: UUID,
    val direction: PostingDirection,
    @field:Min(1)
    val amountMinor: Long,
    @field:Size(min = 3, max = 3)
    val currency: String,
)

data class PostJournalEntryRequest(
    @field:NotBlank
    val externalRef: String,
    @field:NotBlank
    val description: String,
    @field:NotEmpty
    @field:Valid
    val legs: List<PostingLegRequest>,
)

data class ReverseJournalEntryRequest(
    @field:NotBlank
    val reversalExternalRef: String,
    @field:NotBlank
    val reason: String,
)

data class JournalPostingResponse(
    val postingId: UUID,
    val accountId: UUID,
    val direction: PostingDirection,
    val amountMinor: Long,
    val currency: String,
)

data class JournalEntryResponse(
    val journalEntryId: UUID,
    val externalRef: String,
    val description: String,
    val reversesEntryId: UUID?,
    val postedAt: Instant,
    val postings: List<JournalPostingResponse>,
)

@RestController
@RequestMapping("/api/v1/ledger")
class LedgerController(
    private val ledgerService: LedgerService,
) {
    @PostMapping("/accounts")
    fun createAccount(@Valid @RequestBody request: CreateLedgerAccountRequest): ResponseEntity<LedgerAccountResponse> {
        val account = ledgerService.createAccount(
            code = request.code,
            name = request.name,
            accountType = request.accountType,
            currency = request.currency,
        )
        return ResponseEntity.status(HttpStatus.CREATED).body(
            LedgerAccountResponse(
                id = account.id,
                code = account.code,
                name = account.name,
                accountType = account.accountType,
                currency = account.currency,
                createdAt = account.createdAt,
            ),
        )
    }

    @PostMapping("/journal-entries")
    fun postJournalEntry(@Valid @RequestBody request: PostJournalEntryRequest): ResponseEntity<JournalEntryResponse> {
        val posted = ledgerService.postJournalEntry(
            externalRef = request.externalRef,
            description = request.description,
            legs = request.legs.map { leg ->
                PostingLeg(
                    accountId = leg.accountId,
                    direction = leg.direction,
                    amount = Money.of(leg.amountMinor, leg.currency),
                )
            },
        )
        return ResponseEntity.status(HttpStatus.CREATED).body(
            JournalEntryResponse(
                journalEntryId = posted.entry.id,
                externalRef = posted.entry.externalRef,
                description = posted.entry.description,
                reversesEntryId = posted.entry.reversesEntryId,
                postedAt = posted.entry.postedAt,
                postings = posted.postings.map { p ->
                    JournalPostingResponse(
                        postingId = p.id,
                        accountId = p.account.id,
                        direction = p.direction,
                        amountMinor = p.amountMinor,
                        currency = p.currency,
                    )
                },
            ),
        )
    }

    @PostMapping("/journal-entries/{id}/reverse")
    fun reverseJournalEntry(
        @PathVariable id: UUID,
        @Valid @RequestBody request: ReverseJournalEntryRequest,
    ): ResponseEntity<JournalEntryResponse> {
        val reversed = ledgerService.reverseJournalEntry(
            originalEntryId = id,
            reversalExternalRef = request.reversalExternalRef,
            reason = request.reason,
        )
        return ResponseEntity.status(HttpStatus.CREATED).body(
            JournalEntryResponse(
                journalEntryId = reversed.entry.id,
                externalRef = reversed.entry.externalRef,
                description = reversed.entry.description,
                reversesEntryId = reversed.entry.reversesEntryId,
                postedAt = reversed.entry.postedAt,
                postings = reversed.postings.map { p ->
                    JournalPostingResponse(
                        postingId = p.id,
                        accountId = p.account.id,
                        direction = p.direction,
                        amountMinor = p.amountMinor,
                        currency = p.currency,
                    )
                },
            ),
        )
    }

    @GetMapping("/accounts/{id}/balance")
    fun getBalance(
        @PathVariable id: UUID,
        @RequestParam(required = false) asOf: Instant?,
    ): AccountBalance = ledgerService.getAccountBalance(id, asOf)

    @GetMapping("/trial-balance")
    fun getTrialBalance(@RequestParam currency: String): TrialBalance = ledgerService.getTrialBalance(currency)
}
