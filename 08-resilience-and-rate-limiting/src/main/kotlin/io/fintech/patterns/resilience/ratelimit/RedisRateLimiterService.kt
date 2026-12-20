package io.fintech.patterns.resilience.ratelimit

import io.fintech.patterns.resilience.config.RateLimitAlgorithm
import io.fintech.patterns.resilience.config.RateLimitFailureMode
import io.fintech.patterns.resilience.config.RateLimitProperties
import org.slf4j.LoggerFactory
import org.springframework.core.io.ClassPathResource
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.script.DefaultRedisScript
import org.springframework.stereotype.Service
import java.time.Clock
import java.util.UUID
import kotlin.math.ceil

data class RateLimitDecision(
    val allowed: Boolean,
    val limit: Long,
    val remaining: Long,
    val retryAfterMillis: Long,
    val algorithm: RateLimitAlgorithm,
    val degradedFailClosed: Boolean = false,
) {
    val retryAfterSeconds: Long
        get() = if (retryAfterMillis <= 0L) 0L else ceil(retryAfterMillis / 1000.0).toLong().coerceAtLeast(1L)
}

/**
 * Distributed Redis rate limiter supporting both atomic Token Bucket and Sliding Window Log algorithms
 * via server-side Lua scripts, with explicit [RateLimitFailureMode] handling if Redis is unavailable.
 */
@Service
class RedisRateLimiterService(
    private val redisTemplate: StringRedisTemplate,
    private val properties: RateLimitProperties,
    private val clock: Clock,
) {
    private val logger = LoggerFactory.getLogger(javaClass)

    private val tokenBucketScript = loadListScript(TOKEN_BUCKET_SCRIPT)
    private val slidingWindowScript = loadListScript(SLIDING_WINDOW_SCRIPT)

    fun evaluate(
        clientKey: String,
        algorithm: RateLimitAlgorithm = properties.defaultAlgorithm,
    ): RateLimitDecision {
        require(clientKey.isNotBlank()) { "clientKey must not be blank" }

        return try {
            when (algorithm) {
                RateLimitAlgorithm.TOKEN_BUCKET -> evaluateTokenBucket(clientKey)
                RateLimitAlgorithm.SLIDING_WINDOW -> evaluateSlidingWindow(clientKey)
            }
        } catch (ex: Exception) {
            logger.warn(
                "Redis rate limiter unavailable for key '{}' (mode={}): {}",
                clientKey,
                properties.failureMode,
                ex.message,
            )
            handleRedisFailure(algorithm)
        }
    }

    private fun evaluateTokenBucket(clientKey: String): RateLimitDecision {
        val cfg = properties.tokenBucket
        val nowMs = clock.millis()
        val raw = redisTemplate.execute(
            tokenBucketScript,
            listOf("rl:tb:$clientKey"),
            cfg.capacity.toString(),
            cfg.refillTokensPerSecond.toString(),
            nowMs.toString(),
            "1",
        ) ?: error("Token bucket Lua script returned null")

        val allowed = (raw[0] as Number).toLong() == 1L
        val remaining = (raw[1] as Number).toLong()
        val retryAfterMs = (raw[2] as Number).toLong()

        return RateLimitDecision(
            allowed = allowed,
            limit = cfg.capacity,
            remaining = remaining,
            retryAfterMillis = retryAfterMs,
            algorithm = RateLimitAlgorithm.TOKEN_BUCKET,
        )
    }

    private fun evaluateSlidingWindow(clientKey: String): RateLimitDecision {
        val cfg = properties.slidingWindow
        val nowMs = clock.millis()
        val member = "$nowMs-${UUID.randomUUID()}"
        val raw = redisTemplate.execute(
            slidingWindowScript,
            listOf("rl:sw:$clientKey"),
            cfg.maxRequests.toString(),
            cfg.windowMillis.toString(),
            nowMs.toString(),
            member,
        ) ?: error("Sliding window Lua script returned null")

        val allowed = (raw[0] as Number).toLong() == 1L
        val remaining = (raw[1] as Number).toLong()
        val retryAfterMs = (raw[2] as Number).toLong()

        return RateLimitDecision(
            allowed = allowed,
            limit = cfg.maxRequests,
            remaining = remaining,
            retryAfterMillis = retryAfterMs,
            algorithm = RateLimitAlgorithm.SLIDING_WINDOW,
        )
    }

    private fun handleRedisFailure(algorithm: RateLimitAlgorithm): RateLimitDecision {
        val limit = when (algorithm) {
            RateLimitAlgorithm.TOKEN_BUCKET -> properties.tokenBucket.capacity
            RateLimitAlgorithm.SLIDING_WINDOW -> properties.slidingWindow.maxRequests
        }
        return when (properties.failureMode) {
            RateLimitFailureMode.FAIL_OPEN -> RateLimitDecision(
                allowed = true,
                limit = limit,
                remaining = limit,
                retryAfterMillis = 0L,
                algorithm = algorithm,
            )
            RateLimitFailureMode.FAIL_CLOSED -> RateLimitDecision(
                allowed = false,
                limit = limit,
                remaining = 0L,
                retryAfterMillis = 1_000L,
                algorithm = algorithm,
                degradedFailClosed = true,
            )
        }
    }

    companion object {
        const val TOKEN_BUCKET_SCRIPT = "redis/token_bucket.lua"
        const val SLIDING_WINDOW_SCRIPT = "redis/sliding_window.lua"

        @Suppress("UNCHECKED_CAST")
        fun loadListScript(classpathLocation: String): DefaultRedisScript<List<*>> =
            DefaultRedisScript<List<*>>().apply {
                setLocation(ClassPathResource(classpathLocation))
                resultType = List::class.java as Class<List<*>>
            }
    }
}
