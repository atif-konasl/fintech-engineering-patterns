package io.fintech.patterns.resilience.config

import org.springframework.boot.context.properties.ConfigurationProperties

enum class RateLimitAlgorithm {
    TOKEN_BUCKET,
    SLIDING_WINDOW,
}

enum class RateLimitFailureMode {
    /** Allow requests through if Redis is unavailable (prioritizes payment availability). */
    FAIL_OPEN,

    /** Reject requests with 503 if Redis is unavailable (prioritizes abuse/brute-force protection). */
    FAIL_CLOSED,
}

@ConfigurationProperties(prefix = "rate-limit")
data class RateLimitProperties(
    val enabled: Boolean = true,
    val defaultAlgorithm: RateLimitAlgorithm = RateLimitAlgorithm.TOKEN_BUCKET,
    val failureMode: RateLimitFailureMode = RateLimitFailureMode.FAIL_OPEN,
    val tokenBucket: TokenBucketConfig = TokenBucketConfig(),
    val slidingWindow: SlidingWindowConfig = SlidingWindowConfig(),
) {
    data class TokenBucketConfig(
        val capacity: Long = 10,
        val refillTokensPerSecond: Double = 5.0,
    )

    data class SlidingWindowConfig(
        val maxRequests: Long = 10,
        val windowMillis: Long = 1_000,
    )
}
