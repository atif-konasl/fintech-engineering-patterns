package io.fintech.patterns.idempotency.config

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

@ConfigurationProperties(prefix = "idempotency")
data class IdempotencyProperties(
    val lockTtl: Duration = Duration.ofSeconds(30),
    val keyTtl: Duration = Duration.ofHours(24),
)
