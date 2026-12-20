package io.fintech.patterns.fencing.repository

import io.fintech.patterns.fencing.domain.SettlementAuditLogEntity
import io.fintech.patterns.fencing.domain.SettlementBatchEntity
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant
import java.util.UUID

interface SettlementBatchRepository : JpaRepository<SettlementBatchEntity, UUID> {

    /**
     * Storage-side monotonic fencing guard (Kleppmann's fencing token pattern).
     *
     * Even if a worker stalls past its Redis lock TTL (e.g., JVM GC pause) and attempts a late write,
     * PostgreSQL atomically rejects any token `<= last_fencing_token`, returning `0` rows updated.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(
        value = """
            UPDATE settlement_batches
            SET status = :status,
                settled_amount_minor = :settledAmountMinor,
                last_fencing_token = :fencingToken,
                updated_by = :workerId,
                updated_at = :updatedAt
            WHERE id = :id
              AND last_fencing_token < :fencingToken
        """,
        nativeQuery = true,
    )
    fun updateWithFencingToken(
        @Param("id") id: UUID,
        @Param("status") status: String,
        @Param("settledAmountMinor") settledAmountMinor: Long,
        @Param("fencingToken") fencingToken: Long,
        @Param("workerId") workerId: String,
        @Param("updatedAt") updatedAt: Instant,
    ): Int
}

interface SettlementAuditLogRepository : JpaRepository<SettlementAuditLogEntity, UUID> {
    fun findAllByBatchIdOrderByCreatedAtAsc(batchId: UUID): List<SettlementAuditLogEntity>
}
