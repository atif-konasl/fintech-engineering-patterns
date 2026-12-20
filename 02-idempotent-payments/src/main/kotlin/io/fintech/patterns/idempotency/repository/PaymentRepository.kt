package io.fintech.patterns.idempotency.repository

import io.fintech.patterns.idempotency.domain.PaymentEntity
import org.springframework.data.jpa.repository.JpaRepository
import java.util.UUID

interface PaymentRepository : JpaRepository<PaymentEntity, UUID> {
    fun findByMerchantIdAndIdempotencyKey(merchantId: String, idempotencyKey: String): PaymentEntity?
}
