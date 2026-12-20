package io.fintech.patterns.common.test

import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.context.annotation.Bean
import org.testcontainers.redpanda.RedpandaContainer
import org.testcontainers.utility.DockerImageName

/**
 * Shared singleton Redpanda (Kafka-compatible) Testcontainer wired via Spring Boot `@ServiceConnection`.
 */
@TestConfiguration(proxyBeanMethods = false)
class RedpandaTestContainerConfig {

    @Bean(destroyMethod = "")
    @ServiceConnection
    fun redpandaContainer(): RedpandaContainer = SHARED_REDPANDA

    companion object {
        val SHARED_REDPANDA: RedpandaContainer =
            RedpandaContainer(DockerImageName.parse("docker.redpanda.com/redpandadata/redpanda:v24.2.4"))
                .apply { start() }
    }
}
