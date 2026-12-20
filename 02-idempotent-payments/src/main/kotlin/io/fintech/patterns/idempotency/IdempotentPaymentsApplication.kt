package io.fintech.patterns.idempotency

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.context.properties.ConfigurationPropertiesScan
import org.springframework.boot.runApplication
import org.springframework.scheduling.annotation.EnableScheduling

@SpringBootApplication(scanBasePackages = ["io.fintech.patterns.common", "io.fintech.patterns.idempotency"])
@ConfigurationPropertiesScan
@EnableScheduling
class IdempotentPaymentsApplication

fun main(args: Array<String>) {
    runApplication<IdempotentPaymentsApplication>(*args)
}
