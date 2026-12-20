package io.fintech.patterns.resilience.ratelimit

import io.fintech.patterns.resilience.config.RateLimitAlgorithm
import io.fintech.patterns.resilience.config.RateLimitFailureMode
import io.fintech.patterns.resilience.config.RateLimitProperties
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.data.redis.RedisConnectionFailureException
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.script.RedisScript
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

class RateLimiterLuaAndFailureModeTest {

    private val fixedClock = Clock.fixed(Instant.parse("2026-12-20T12:00:00Z"), ZoneOffset.UTC)

    @Test
    fun `loads token_bucket and sliding_window Lua scripts cleanly from classpath`() {
        val tb = RedisRateLimiterService.loadListScript(RedisRateLimiterService.TOKEN_BUCKET_SCRIPT)
        val sw = RedisRateLimiterService.loadListScript(RedisRateLimiterService.SLIDING_WINDOW_SCRIPT)

        assertThat(tb.scriptAsString).contains("HMGET", "HSET", "PEXPIRE")
        assertThat(sw.scriptAsString).contains("ZREMRANGEBYSCORE", "ZCARD", "ZADD", "PEXPIRE")
    }

    @Test
    fun `FAIL_OPEN admits traffic gracefully when Redis is unreachable`() {
        val service = RedisRateLimiterService(
            redisTemplate = failingRedisTemplate(),
            properties = RateLimitProperties(failureMode = RateLimitFailureMode.FAIL_OPEN),
            clock = fixedClock,
        )

        val decision = service.evaluate("client-1", RateLimitAlgorithm.TOKEN_BUCKET)

        assertThat(decision.allowed).isTrue()
        assertThat(decision.degradedFailClosed).isFalse()
    }

    @Test
    fun `FAIL_CLOSED rejects traffic with degradedFailClosed flag when Redis is unreachable`() {
        val service = RedisRateLimiterService(
            redisTemplate = failingRedisTemplate(),
            properties = RateLimitProperties(failureMode = RateLimitFailureMode.FAIL_CLOSED),
            clock = fixedClock,
        )

        val decision = service.evaluate("client-otp", RateLimitAlgorithm.SLIDING_WINDOW)

        assertThat(decision.allowed).isFalse()
        assertThat(decision.degradedFailClosed).isTrue()
        assertThat(decision.retryAfterSeconds).isEqualTo(1L)
    }

    private fun failingRedisTemplate(): StringRedisTemplate = object : StringRedisTemplate() {
        override fun <T : Any> execute(
            script: RedisScript<T>,
            keys: MutableList<String>,
            vararg args: Any?,
        ): T {
            throw RedisConnectionFailureException("Simulated Redis connection loss")
        }
    }
}
