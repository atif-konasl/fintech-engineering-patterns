package io.fintech.patterns.idempotency.service

import com.fasterxml.jackson.databind.ObjectMapper
import io.fintech.patterns.common.error.UnprocessableEntityException
import io.fintech.patterns.idempotency.config.IdempotencyProperties
import io.fintech.patterns.idempotency.domain.IdempotencyStatus
import io.fintech.patterns.idempotency.repository.IdempotencyRecordRepository
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.util.UUID

class IdempotencyInProgressException(
    val retryAfterSeconds: Long = 1L,
    message: String,
) : RuntimeException(message)

data class IdempotentExecutionResult(
    val statusCode: Int,
    val responseBodyJson: String,
    val replayed: Boolean,
)

/**
 * Coordinates atomic PostgreSQL-backed idempotency for mutating FinTech endpoints.
 *
 * Lifecycle:
 * 1. Short `REQUIRES_NEW` tx atomically claims `(merchantId, idempotencyKey)` via `INSERT ... ON CONFLICT DO NOTHING`.
 *    - If already exists: inspects row under `FOR UPDATE`, validates SHA-256 `requestHash`, replays `COMPLETED`,
 *      rejects active `IN_PROGRESS` with `409 Conflict`, or reclaims expired `IN_PROGRESS` locks.
 * 2. Fresh `REQUIRES_NEW` tx executes the business write AND transitions the idempotency record to `COMPLETED`
 *    with the serialized response body in a single atomic commit.
 * 3. If an unexpected runtime failure aborts step 2, a cleanup `REQUIRES_NEW` tx deletes the `IN_PROGRESS` claim
 *    so the client can safely retry with the same `Idempotency-Key`.
 */
@Service
class IdempotencyService(
    private val idempotencyRecordRepository: IdempotencyRecordRepository,
    private val objectMapper: ObjectMapper,
    private val properties: IdempotencyProperties,
    transactionManager: PlatformTransactionManager,
    private val clock: Clock,
) {
    private val requiresNewTx = TransactionTemplate(transactionManager).apply {
        propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRES_NEW
    }

    fun <T : Any> execute(
        merchantId: String,
        idempotencyKey: String,
        requestHash: String,
        successStatus: HttpStatus = HttpStatus.CREATED,
        onClaimAcquired: () -> Unit = {},
        action: () -> T,
    ): IdempotentExecutionResult {
        require(merchantId.isNotBlank()) { "merchantId must not be blank" }
        require(idempotencyKey.isNotBlank()) { "Idempotency-Key must not be blank" }
        require(idempotencyKey.length <= 128) { "Idempotency-Key length must not exceed 128 characters" }

        when (val claim = claimOrInspect(merchantId, idempotencyKey, requestHash)) {
            is ClaimOutcome.Replayed -> return IdempotentExecutionResult(
                statusCode = claim.statusCode,
                responseBodyJson = claim.responseBodyJson,
                replayed = true,
            )
            is ClaimOutcome.Acquired -> {
                return try {
                    onClaimAcquired()
                    executeAndComplete(claim.recordId, successStatus, action)
                } catch (ex: Throwable) {
                    releaseClaimQuietly(claim.recordId)
                    throw ex
                }
            }
        }
    }

    fun cleanupExpired(): Int =
        checkNotNull(
            requiresNewTx.execute {
                idempotencyRecordRepository.deleteExpiredBefore(clock.instant())
            },
        )

    private fun claimOrInspect(
        merchantId: String,
        idempotencyKey: String,
        requestHash: String,
    ): ClaimOutcome {
        repeat(MAX_CLAIM_RETRIES) {
            val outcome = requiresNewTx.execute {
                val now = clock.instant()
                val newId = UUID.randomUUID()
                val inserted = idempotencyRecordRepository.tryInsertClaim(
                    id = newId,
                    merchantId = merchantId,
                    idempotencyKey = idempotencyKey,
                    requestHash = requestHash,
                    lockedUntil = now.plus(properties.lockTtl),
                    expiresAt = now.plus(properties.keyTtl),
                    now = now,
                )

                if (inserted == 1) {
                    return@execute ClaimOutcome.Acquired(newId)
                }

                val existing = idempotencyRecordRepository.findForUpdate(merchantId, idempotencyKey)
                    ?: return@execute null // Released concurrently between ON CONFLICT and SELECT; retry claim

                if (existing.requestHash != requestHash) {
                    throw UnprocessableEntityException(
                        message = "Idempotency-Key '$idempotencyKey' was already used with a different request payload",
                        errorCode = "IDEMPOTENCY_KEY_PAYLOAD_MISMATCH",
                    )
                }

                when (existing.status) {
                    IdempotencyStatus.COMPLETED -> ClaimOutcome.Replayed(
                        statusCode = checkNotNull(existing.responseStatus) { "Completed record missing responseStatus" },
                        responseBodyJson = checkNotNull(existing.responseBody) { "Completed record missing responseBody" },
                    )
                    IdempotencyStatus.IN_PROGRESS -> {
                        if (existing.lockedUntil.isAfter(now)) {
                            throw IdempotencyInProgressException(
                                retryAfterSeconds = 1L,
                                message = "A request with Idempotency-Key '$idempotencyKey' is currently in progress",
                            )
                        }
                        // Stale lock from a crashed worker: atomically reclaim ownership
                        existing.reclaimLock(newLockedUntil = now.plus(properties.lockTtl), now = now)
                        idempotencyRecordRepository.saveAndFlush(existing)
                        ClaimOutcome.Acquired(existing.id)
                    }
                }
            }

            if (outcome != null) {
                return outcome
            }
        }

        throw IdempotencyInProgressException(
            retryAfterSeconds = 1L,
            message = "Unable to claim Idempotency-Key '$idempotencyKey' due to concurrent contention",
        )
    }

    private fun <T : Any> executeAndComplete(
        recordId: UUID,
        successStatus: HttpStatus,
        action: () -> T,
    ): IdempotentExecutionResult =
        checkNotNull(
            requiresNewTx.execute {
                val payload = action()
                val responseJson = objectMapper.writeValueAsString(payload)
                val record = idempotencyRecordRepository.findById(recordId)
                    .orElseThrow { IllegalStateException("Idempotency claim $recordId disappeared before completion") }
                record.markCompleted(
                    httpStatus = successStatus.value(),
                    bodyJson = responseJson,
                    now = clock.instant(),
                )
                idempotencyRecordRepository.saveAndFlush(record)
                IdempotentExecutionResult(
                    statusCode = successStatus.value(),
                    responseBodyJson = responseJson,
                    replayed = false,
                )
            },
        )

    private fun releaseClaimQuietly(recordId: UUID) {
        runCatching {
            requiresNewTx.executeWithoutResult {
                idempotencyRecordRepository.deleteInProgressClaim(recordId)
            }
        }
    }

    private sealed interface ClaimOutcome {
        data class Acquired(val recordId: UUID) : ClaimOutcome
        data class Replayed(val statusCode: Int, val responseBodyJson: String) : ClaimOutcome
    }

    companion object {
        private const val MAX_CLAIM_RETRIES = 3
    }
}
