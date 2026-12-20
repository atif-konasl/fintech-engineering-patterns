package io.fintech.patterns.ledger.repository

import io.fintech.patterns.ledger.domain.JournalEntryEntity
import io.fintech.patterns.ledger.domain.LedgerAccountEntity
import io.fintech.patterns.ledger.domain.PostingEntity
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant
import java.util.UUID

interface LedgerAccountRepository : JpaRepository<LedgerAccountEntity, UUID> {
    fun findByCode(code: String): LedgerAccountEntity?
}

interface JournalEntryRepository : JpaRepository<JournalEntryEntity, UUID> {
    fun findByExternalRef(externalRef: String): JournalEntryEntity?
    fun existsByReversesEntryId(reversesEntryId: UUID): Boolean
}

interface PostingTotalsProjection {
    val totalDebits: Long
    val totalCredits: Long
}

interface PostingRepository : JpaRepository<PostingEntity, UUID> {

    @Query("SELECT p FROM PostingEntity p JOIN FETCH p.account WHERE p.journalEntry.id = :journalEntryId ORDER BY p.createdAt ASC, p.id ASC")
    fun findAllByJournalEntryIdWithAccount(@Param("journalEntryId") journalEntryId: UUID): List<PostingEntity>

    @Query(
        value = """
            SELECT
                COALESCE(SUM(CASE WHEN direction = 'DEBIT' THEN amount_minor ELSE 0 END), 0) AS totalDebits,
                COALESCE(SUM(CASE WHEN direction = 'CREDIT' THEN amount_minor ELSE 0 END), 0) AS totalCredits
            FROM postings
            WHERE account_id = :accountId
        """,
        nativeQuery = true,
    )
    fun sumTotalsForAccount(@Param("accountId") accountId: UUID): PostingTotalsProjection

    @Query(
        value = """
            SELECT
                COALESCE(SUM(CASE WHEN direction = 'DEBIT' THEN amount_minor ELSE 0 END), 0) AS totalDebits,
                COALESCE(SUM(CASE WHEN direction = 'CREDIT' THEN amount_minor ELSE 0 END), 0) AS totalCredits
            FROM postings
            WHERE account_id = :accountId
              AND created_at <= :asOf
        """,
        nativeQuery = true,
    )
    fun sumTotalsForAccountAsOf(
        @Param("accountId") accountId: UUID,
        @Param("asOf") asOf: Instant,
    ): PostingTotalsProjection

    @Query(
        value = """
            SELECT
                COALESCE(SUM(CASE WHEN direction = 'DEBIT' THEN amount_minor ELSE 0 END), 0) AS totalDebits,
                COALESCE(SUM(CASE WHEN direction = 'CREDIT' THEN amount_minor ELSE 0 END), 0) AS totalCredits
            FROM postings
            WHERE currency = :currency
        """,
        nativeQuery = true,
    )
    fun sumTrialBalanceForCurrency(@Param("currency") currency: String): PostingTotalsProjection
}
