package io.fintech.patterns.outbox.config

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

@ConfigurationProperties(prefix = "outbox")
data class OutboxProperties(
    val paymentTopic: String = "payment.events",
    val batchSize: Int = 50,
    val maxAttempts: Int = 5,
    val baseRetryDelay: Duration = Duration.ofSeconds(2),
    val relayEnabled: Boolean = true,
)
