package io.fintech.patterns.common.test

import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.context.annotation.Bean
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName

/**
 * Shared singleton PostgreSQL 16 Testcontainer wired via Spring Boot `@ServiceConnection`.
 *
 * `destroyMethod = ""` prevents Spring context teardown from stopping the singleton container
 * before subsequent test classes finish; Testcontainers Ryuk reaps it when the JVM exits.
 */
@TestConfiguration(proxyBeanMethods = false)
class PostgresTestContainerConfig {

    @Bean(destroyMethod = "")
    @ServiceConnection
    fun postgresContainer(): PostgreSQLContainer<*> = SHARED_POSTGRES

    companion object {
        val SHARED_POSTGRES: PostgreSQLContainer<*> =
            PostgreSQLContainer(DockerImageName.parse("postgres:16-alpine"))
                .withDatabaseName("fintech_test")
                .withUsername("fintech")
                .withPassword("fintech")
                .apply { start() }
    }
}
