package io.fintech.patterns.saga.config

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

@ConfigurationProperties(prefix = "saga")
data class SagaProperties(
    val recoveryEnabled: Boolean = true,
    val recoveryLease: Duration = Duration.ofSeconds(30),
    val recoveryBatchSize: Int = 20,
)
