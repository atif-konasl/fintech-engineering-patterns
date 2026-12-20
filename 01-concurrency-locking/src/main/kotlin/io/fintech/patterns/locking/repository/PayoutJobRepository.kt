package io.fintech.patterns.locking.repository

import io.fintech.patterns.locking.domain.PayoutJobEntity
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.util.UUID

interface PayoutJobRepository : JpaRepository<PayoutJobEntity, UUID> {

    /**
     * Claims up to [limit] pending jobs without blocking other workers.
     *
     * Locked rows are skipped immediately by PostgreSQL rather than queuing behind other workers.
     */
    @Query(
        value = """
            SELECT * FROM payout_jobs
            WHERE status = 'PENDING'
            ORDER BY created_at ASC, id ASC
            LIMIT :limit
            FOR UPDATE SKIP LOCKED
        """,
        nativeQuery = true,
    )
    fun claimPendingBatch(@Param("limit") limit: Int): List<PayoutJobEntity>
}
