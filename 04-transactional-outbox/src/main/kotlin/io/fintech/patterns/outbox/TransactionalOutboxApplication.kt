package io.fintech.patterns.outbox

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.context.properties.ConfigurationPropertiesScan
import org.springframework.boot.runApplication
import org.springframework.scheduling.annotation.EnableScheduling

@SpringBootApplication(scanBasePackages = ["io.fintech.patterns.common", "io.fintech.patterns.outbox"])
@ConfigurationPropertiesScan
@EnableScheduling
class TransactionalOutboxApplication

fun main(args: Array<String>) {
    runApplication<TransactionalOutboxApplication>(*args)
}
