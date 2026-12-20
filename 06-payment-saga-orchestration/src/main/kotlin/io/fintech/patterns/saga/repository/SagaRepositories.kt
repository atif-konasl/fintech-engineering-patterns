package io.fintech.patterns.saga.repository

import io.fintech.patterns.saga.domain.PaymentSagaEntity
import io.fintech.patterns.saga.domain.SagaStepLogEntity
import io.fintech.patterns.saga.domain.SagaWalletEntity
import io.fintech.patterns.saga.domain.WalletHoldEntity
import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant
import java.util.UUID

interface SagaWalletRepository : JpaRepository<SagaWalletEntity, UUID> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT w FROM SagaWalletEntity w WHERE w.id = :id")
    fun findByIdForUpdate(@Param("id") id: UUID): SagaWalletEntity?
}

interface WalletHoldRepository : JpaRepository<WalletHoldEntity, UUID> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT h FROM WalletHoldEntity h WHERE h.paymentId = :paymentId")
    fun findByPaymentIdForUpdate(@Param("paymentId") paymentId: UUID): WalletHoldEntity?

    fun findByPaymentId(paymentId: UUID): WalletHoldEntity?
}

interface PaymentSagaRepository : JpaRepository<PaymentSagaEntity, UUID> {
    fun findByPaymentId(paymentId: UUID): PaymentSagaEntity?

    @Query(
        value = """
            SELECT * FROM payment_sagas
            WHERE state NOT IN ('COMPLETED', 'FAILED')
              AND next_retry_at <= :now
            ORDER BY next_retry_at ASC, updated_at ASC, id ASC
            LIMIT :limit
            FOR UPDATE SKIP LOCKED
        """,
        nativeQuery = true,
    )
    fun claimRecoverableSagas(
        @Param("now") now: Instant,
        @Param("limit") limit: Int,
    ): List<PaymentSagaEntity>
}

interface SagaStepLogRepository : JpaRepository<SagaStepLogEntity, UUID> {
    fun findAllBySagaIdOrderByCreatedAtAsc(sagaId: UUID): List<SagaStepLogEntity>
}
