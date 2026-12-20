package io.fintech.patterns.fencing.service

import io.fintech.patterns.common.error.ConflictException
import org.springframework.core.io.ClassPathResource
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.script.DefaultRedisScript
import org.springframework.stereotype.Service
import java.time.Duration
import java.util.UUID

data class FencedLockLease(
    val resourceKey: String,
    val lockKey: String,
    val ownerToken: String,
    val fencingToken: Long,
    val ttl: Duration,
) {
    init {
        require(resourceKey.isNotBlank()) { "resourceKey must not be blank" }
        require(ownerToken.isNotBlank()) { "ownerToken must not be blank" }
        require(fencingToken > 0L) { "fencingToken must be strictly positive, got $fencingToken" }
        require(ttl.toMillis() > 0L) { "ttl must be strictly positive" }
    }
}

/**
 * Redis distributed lock backed by atomic Lua scripts issuing monotonic fencing tokens.
 *
 * Guarantees:
 * - Mutual exclusion during normal operation (`SET NX PX` + `INCR` in one atomic Lua execution).
 * - Owner-checked lease renewal (`GET == owner` before `PEXPIRE`).
 * - Owner-checked release (`GET == owner` before `DEL`) so a stalled worker can never delete
 *   another worker's active lock.
 */
@Service
class RedisFencedLockService(
    private val redisTemplate: StringRedisTemplate,
) {
    private val acquireScript = loadLongScript(ACQUIRE_SCRIPT_PATH)
    private val extendScript = loadLongScript(EXTEND_SCRIPT_PATH)
    private val releaseScript = loadLongScript(RELEASE_SCRIPT_PATH)

    fun tryAcquire(
        resourceKey: String,
        ttl: Duration = DEFAULT_LOCK_TTL,
        ownerToken: String = UUID.randomUUID().toString(),
    ): FencedLockLease? {
        require(resourceKey.isNotBlank()) { "resourceKey must not be blank" }
        val ttlMs = ttl.toMillis()
        require(ttlMs > 0L) { "ttl must be > 0ms" }

        val lockKey = lockKeyFor(resourceKey)
        val seqKey = fencingSequenceKeyFor(resourceKey)

        val token = redisTemplate.execute(
            acquireScript,
            listOf(lockKey, seqKey),
            ownerToken,
            ttlMs.toString(),
        ) ?: 0L

        return if (token > 0L) {
            FencedLockLease(
                resourceKey = resourceKey,
                lockKey = lockKey,
                ownerToken = ownerToken,
                fencingToken = token,
                ttl = ttl,
            )
        } else {
            null
        }
    }

    fun extend(lease: FencedLockLease, newTtl: Duration = lease.ttl): Boolean {
        val ttlMs = newTtl.toMillis()
        require(ttlMs > 0L) { "newTtl must be > 0ms" }

        val result = redisTemplate.execute(
            extendScript,
            listOf(lease.lockKey),
            lease.ownerToken,
            ttlMs.toString(),
        ) ?: 0L
        return result == 1L
    }

    fun release(lease: FencedLockLease): Boolean {
        val result = redisTemplate.execute(
            releaseScript,
            listOf(lease.lockKey),
            lease.ownerToken,
        ) ?: 0L
        return result == 1L
    }

    fun <T> withFencedLock(
        resourceKey: String,
        ttl: Duration = DEFAULT_LOCK_TTL,
        action: (FencedLockLease) -> T,
    ): T {
        val lease = tryAcquire(resourceKey = resourceKey, ttl = ttl)
            ?: throw ConflictException(
                message = "Resource '$resourceKey' is currently locked by another worker",
                errorCode = "DISTRIBUTED_LOCK_UNAVAILABLE",
            )
        return try {
            action(lease)
        } finally {
            release(lease)
        }
    }

    companion object {
        const val ACQUIRE_SCRIPT_PATH = "redis/acquire_fenced_lock.lua"
        const val EXTEND_SCRIPT_PATH = "redis/extend_fenced_lock.lua"
        const val RELEASE_SCRIPT_PATH = "redis/release_fenced_lock.lua"
        val DEFAULT_LOCK_TTL: Duration = Duration.ofSeconds(10)

        fun lockKeyFor(resourceKey: String): String = "lock:$resourceKey"
        fun fencingSequenceKeyFor(resourceKey: String): String = "fencing-seq:$resourceKey"

        fun loadLongScript(classpathLocation: String): DefaultRedisScript<Long> =
            DefaultRedisScript<Long>().apply {
                setLocation(ClassPathResource(classpathLocation))
                resultType = Long::class.java
            }
    }
}
