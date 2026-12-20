package io.fintech.patterns.common.test

import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.context.annotation.Bean
import org.testcontainers.containers.GenericContainer
import org.testcontainers.utility.DockerImageName

/**
 * Shared singleton Redis 7 Testcontainer wired via Spring Boot `@ServiceConnection(name = "redis")`.
 */
@TestConfiguration(proxyBeanMethods = false)
class RedisTestContainerConfig {

    @Bean(destroyMethod = "")
    @ServiceConnection(name = "redis")
    fun redisContainer(): GenericContainer<*> = SHARED_REDIS

    companion object {
        val SHARED_REDIS: GenericContainer<*> =
            GenericContainer(DockerImageName.parse("redis:7-alpine"))
                .withExposedPorts(6379)
                .apply { start() }
    }
}
