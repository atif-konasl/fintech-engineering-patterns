package io.fintech.patterns.locking

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.runApplication

@SpringBootApplication(scanBasePackages = ["io.fintech.patterns.common", "io.fintech.patterns.locking"])
class ConcurrencyLockingApplication

fun main(args: Array<String>) {
    runApplication<ConcurrencyLockingApplication>(*args)
}
