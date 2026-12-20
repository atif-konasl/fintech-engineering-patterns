package io.fintech.patterns.resilience

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.context.properties.ConfigurationPropertiesScan
import org.springframework.boot.runApplication

@SpringBootApplication(scanBasePackages = ["io.fintech.patterns.common", "io.fintech.patterns.resilience"])
@ConfigurationPropertiesScan
class ResilienceAndRateLimitingApplication

fun main(args: Array<String>) {
    runApplication<ResilienceAndRateLimitingApplication>(*args)
}
