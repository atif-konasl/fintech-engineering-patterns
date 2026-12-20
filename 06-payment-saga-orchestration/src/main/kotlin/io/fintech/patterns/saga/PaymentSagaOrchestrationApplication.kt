package io.fintech.patterns.saga

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.context.properties.ConfigurationPropertiesScan
import org.springframework.boot.runApplication
import org.springframework.scheduling.annotation.EnableScheduling

@SpringBootApplication(scanBasePackages = ["io.fintech.patterns.common", "io.fintech.patterns.saga"])
@ConfigurationPropertiesScan
@EnableScheduling
class PaymentSagaOrchestrationApplication

fun main(args: Array<String>) {
    runApplication<PaymentSagaOrchestrationApplication>(*args)
}
