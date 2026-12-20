package io.fintech.patterns.idempotency.repository

import io.fintech.patterns.idempotency.domain.IdempotencyRecordEntity
import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant
import java.util.UUID

interface IdempotencyRecordRepository : JpaRepository<IdempotencyRecordEntity, UUID> {

    /**
     * Atomically inserts an `IN_PROGRESS` claim without throwing a unique-constraint error
     * that would abort the surrounding PostgreSQL transaction (`SQLSTATE 25P02`).
     *
     * @return `1` if this request won the claim, `0` if a record already exists for `(merchantId, idempotencyKey)`.
     */
    @Modifying
    @Query(
        value = """
            INSERT INTO idempotency_records (
                id, merchant_id, idempotency_key, request_hash, status,
                locked_until, expires_at, created_at, updated_at
            ) VALUES (
                :id, :merchantId, :idempotencyKey, :requestHash, 'IN_PROGRESS',
                :lockedUntil, :expiresAt, :now, :now
            )
            ON CONFLICT (merchant_id, idempotency_key) DO NOTHING
        """,
        nativeQuery = true,
    )
    fun tryInsertClaim(
        @Param("id") id: UUID,
        @Param("merchantId") merchantId: String,
        @Param("idempotencyKey") idempotencyKey: String,
        @Param("requestHash") requestHash: String,
        @Param("lockedUntil") lockedUntil: Instant,
        @Param("expiresAt") expiresAt: Instant,
        @Param("now") now: Instant,
    ): Int

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query(
        """
        SELECT r FROM IdempotencyRecordEntity r
        WHERE r.merchantId = :merchantId AND r.idempotencyKey = :idempotencyKey
        """,
    )
    fun findForUpdate(
        @Param("merchantId") merchantId: String,
        @Param("idempotencyKey") idempotencyKey: String,
    ): IdempotencyRecordEntity?

    @Modifying
    @Query(
        value = """
            DELETE FROM idempotency_records
            WHERE id = :id AND status = 'IN_PROGRESS'
        """,
        nativeQuery = true,
    )
    fun deleteInProgressClaim(@Param("id") id: UUID): Int

    @Modifying
    @Query("DELETE FROM IdempotencyRecordEntity r WHERE r.expiresAt < :cutoff")
    fun deleteExpiredBefore(@Param("cutoff") cutoff: Instant): Int
}
